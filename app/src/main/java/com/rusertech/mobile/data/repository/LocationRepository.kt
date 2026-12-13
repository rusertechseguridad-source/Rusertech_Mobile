package com.rusertech.mobile.data.repository

import com.rusertech.mobile.data.local.db.LocationDao
import com.rusertech.mobile.data.local.db.LocationEntity
import com.rusertech.mobile.data.local.prefs.UserPreferences
import com.rusertech.mobile.data.remote.api.HubRawPayload
import com.rusertech.mobile.data.remote.api.IngestMapper
import com.rusertech.mobile.data.remote.api.TrackingApi
import com.rusertech.mobile.domain.model.LocationPoint
import com.rusertech.mobile.domain.model.UserIdentity
import com.rusertech.mobile.util.NetworkUtil
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class LocationRepository @Inject constructor(
    private val dao: LocationDao,
    private val api: TrackingApi,
    private val networkUtil: NetworkUtil,
    private val prefs: UserPreferences
) {
    /** Siempre persiste localmente primero. Intento inmediato si hay red. */
    suspend fun saveLocation(identity: UserIdentity, point: LocationPoint) {
        val entity = LocationEntity(
            latitude = point.latitude, longitude = point.longitude,
            accuracy = point.accuracy, speed = point.speed,
            heading = point.heading, altitude = point.altitude,
            battery = point.battery, timestamp = point.timestamp,
            tripId = point.tripId ?: identity.freeTripId,
            isHeartbeat = point.isHeartbeat, fixAgeSeconds = point.fixAgeSeconds,
            plate = identity.plate.ifBlank { null },
            authorizationId = identity.authorizationId,
            documentId = identity.documentId.ifBlank { null },
            driverState = prefs.driverStateSnapshot()
        )
        val id = dao.insert(entity)

        if (networkUtil.isOnline() && identity.canSync) {
            tryImmediateSend(identity, entity.copy(id = id))
        }
    }

    /**
     * Última posición conocida en Room, sincronizada o no. La usa el
     * heartbeat cuando el servicio arranca sin fix y no tiene nada en
     * memoria que reportar.
     */
    suspend fun lastKnownPoint(): LocationEntity? = dao.getMostRecent()

    /**
     * 1.3.0, servidor propio: sube el lote pendiente a `POST /ingest`
     * ([IngestMapper]). Sin assetID no se manda nada (queda en Room).
     * - 200: se marcan enviados.
     * - 400: el servidor no acepta el formato. NO se descartan (mientras se
     *   ajusta el contrato, descartar perdería el recorrido): quedan en Room
     *   y se reintenta en el próximo ciclo.
     * - Otro código o sin red: quedan para el próximo ciclo.
     * Un heartbeat va como latido (eventID 11, hora del envío); si no se
     * conoce la antigüedad de su posición, se marca enviado sin subirlo.
     */
    suspend fun syncPending(identity: UserIdentity): Result<Int> = runCatching {
        if (!identity.canSync) return@runCatching 0
        if (identity.deviceActivated) return@runCatching syncToIngest()
        val pending = dao.getUnsynced(50)
        if (pending.isEmpty()) return@runCatching 0

        val driverState = prefs.driverStateSnapshot()
        // 1.2.0: un 422 con `index` descarta ese punto y el resto se reenvía
        // en el acto (tope: un reenvío por punto del lote).
        var batch = pending
        var resends = 0
        while (batch.isNotEmpty()) {
        val response = api.ingestBatch(identity.apiKeyHeader, batch.map { it.toHubPayload(identity, driverState) })

        // TODO (Track 2): Manejar el cierre remoto de viaje desde el dashboard web.
        // Si el operador finaliza el viaje (el TripId enviado ya está cerrado), el backend
        // debería devolver un HTTP 409 Conflict o un 200 OK con { trip_closed: true }.
        // Al recibir esta respuesta, la app debe limpiar 'UserPreferences.activeTrip'
        // y detener el TrackingService, informando al conductor "Viaje finalizado por operador".

        when {
            response.isSuccessful -> {
                dao.markSynced(batch.map { it.id })
                batch = emptyList()
            }
            // I4 — regla §3.1: un 422 NO se reintenta. Sin esta rama, un lote
            // inválido (ej.: el operador renombró la patente en la base) se
            // reintentaría cada 15 min PARA SIEMPRE y, como la cola es FIFO,
            // taparía todos los puntos nuevos detrás de él.
            // 1.2.0: con `index` se descarta solo ese punto y el resto se reenvía enseguida.
            response.code() == 422 -> {
                val index = com.rusertech.mobile.util.BatchError.invalidIndex(response.errorBody()?.string(), batch.size)
                val bad = if (index != null && resends < pending.size) listOf(batch[index]) else batch
                dao.markSynced(bad.map { it.id })  // cuarentena: no se reenvían
                android.util.Log.e(
                    "LocationRepository",
                    "${bad.size} de ${batch.size} puntos DESCARTADOS por 422 (payload inválido para el backend). No se reintenta (§3.1)."
                )
                batch = batch - bad.toSet()
                resends++
            }
            else -> {
                response.errorBody()?.close()
                throw IllegalStateException("Sync falló con HTTP ${response.code()}")
            }
        }
        }

        dao.purgeSynced(System.currentTimeMillis() - 86_400_000L)
        pending.size
    }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }

    fun getUnsyncedCount(): Flow<Int> = dao.getUnsyncedCount()

    /**
     * Un solo envío a /ingest a la vez: el lote del SyncWorker y el envío
     * inmediato no suben el mismo punto dos veces.
     */
    private val ingestMutex = Mutex()

    private suspend fun syncToIngest(): Int = ingestMutex.withLock {
        val asset = prefs.assetId()?.toLongOrNull() ?: return@withLock 0
        // Antes del envío: con un 400 fijo el ciclo termina en error y la
        // purga no correría nunca.
        dao.purgeSynced(System.currentTimeMillis() - 86_400_000L)
        var sent = 0
        // Rechazados con 400 en este ciclo: se saltean para que no frenen al
        // resto de la cola; quedan en Room y se reintentan en el próximo.
        val rejectedIds = mutableListOf<Long>()
        while (true) {
            val pending = if (rejectedIds.isEmpty()) dao.getUnsynced(50) else dao.getUnsyncedExcept(rejectedIds, 50)
            if (pending.isEmpty()) break
            val (sendable, skip) = pending.partition { it.fixTimeMs() != null }
            if (skip.isNotEmpty()) dao.markSynced(skip.map { it.id })
            if (sendable.isEmpty()) continue
            val response = api.ingestPoints(sendable.map { it.toIngest(asset) })
            if (response.isSuccessful) {
                response.body()
                dao.markSynced(sendable.map { it.id })
                sent += sendable.size
                if (pending.size < 50) break
                continue
            }
            val code = response.code()
            response.errorBody()?.close()
            if (code != 400) throw IllegalStateException("Ingesta falló con HTTP $code")
            // 400: un punto inválido no tiene que trabar al resto del lote.
            // Se mandan de a uno; los rechazados se saltean en este ciclo.
            var rejected = 0
            for (point in sendable) {
                val r = api.ingestPoints(listOf(point.toIngest(asset)))
                r.errorBody()?.close()
                when {
                    r.isSuccessful -> { dao.markSynced(listOf(point.id)); sent++ }
                    r.code() == 400 -> { rejected++; rejectedIds += point.id }
                    else -> throw IllegalStateException("Ingesta falló con HTTP ${r.code()}")
                }
            }
            android.util.Log.e("LocationRepository", "/ingest rechazó con 400 $rejected de ${sendable.size} puntos: quedan en Room")
            // Todos rechazados: el problema es del formato, no de un punto.
            // Se corta el ciclo para no mandar toda la cola de a uno.
            if (rejected == sendable.size) {
                throw IllegalStateException("Ingesta: lote entero rechazado con HTTP 400")
            }
        }
        if (rejectedIds.isNotEmpty()) {
            throw IllegalStateException("Ingesta: ${rejectedIds.size} puntos rechazados con HTTP 400")
        }
        sent
    }

    private fun LocationEntity.toIngest(asset: Long) = if (isHeartbeat) IngestMapper.heartbeat(
        assetId = asset,
        sentAtMs = timestamp,
        latitude = latitude,
        longitude = longitude,
        batteryPct = battery
    ) else IngestMapper.position(
        assetId = asset,
        fixTimeMs = fixTimeMs() ?: timestamp,
        latitude = latitude,
        longitude = longitude,
        speedMs = speed,
        headingDeg = heading,
        batteryPct = battery
    )

    private suspend fun tryImmediateSend(identity: UserIdentity, entity: LocationEntity) {
        if (identity.deviceActivated) {
            // Si el lote está subiendo, este punto sale en ese ciclo o en el
            // siguiente: nunca dos envíos a la vez.
            if (!ingestMutex.tryLock()) return
            try {
                val asset = prefs.assetId()?.toLongOrNull() ?: return
                if (entity.fixTimeMs() == null) return
                val resp = api.ingestPoints(listOf(entity.toIngest(asset)))
                resp.errorBody()?.close()
                if (resp.isSuccessful) dao.markSynced(listOf(entity.id))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) { /* WorkManager reintentará */ }
            finally { ingestMutex.unlock() }
            return
        }
        try {
            val driverState = prefs.driverStateSnapshot()
            val resp = api.ingest(identity.apiKeyHeader, entity.toHubPayload(identity, driverState))
            if (resp.isSuccessful) dao.markSynced(listOf(entity.id))
        } catch (_: Exception) { /* WorkManager reintentará */ }
    }

    /** Convierte una LocationEntity al formato HubRawPayload del backend web. */
    private fun LocationEntity.toHubPayload(identity: UserIdentity, driverState: String?) = HubRawPayload(
        userAvl = identity.avlUserCode,
        asset = plate ?: identity.plate,
        // Unificación MobileCode: SIEMPRE el avlUserCode que devolvió el login
        // (antes iba el código de activación y el backend usaba otro valor).
        mobileCode = identity.avlUserCode,
        driverDni = documentId ?: identity.documentId,
        latitude = latitude,
        longitude = longitude,
        date = Instant.ofEpochMilli(timestamp)
            .atOffset(ZoneOffset.UTC)
            .format(DateTimeFormatter.ISO_INSTANT),
        speed = (speed * 3.6f).toDouble(),  // m/s → km/h para el backend
        course = heading.toDouble(),
        ignition = if (speed > 0) 1 else 0,
        battery = battery,
        code = null,  // Sin evento — es telemetría pura
        shipment = null,
        tripId = tripId,
        authorizationId = authorizationId,
        // Filas anteriores a la v7 no lo tienen: el estado vigente al enviar.
        driverState = this.driverState ?: driverState,
        // Telemetría pura viaja sin Meta. El heartbeat se declara: posición
        // reutilizada + antigüedad, mismas claves staleLocation/staleAgeSeconds
        // que usan los eventos emitidos sin fix.
        meta = if (isHeartbeat) JsonObject(
            buildMap {
                put("heartbeat", JsonPrimitive("true"))
                put("staleLocation", JsonPrimitive("true"))
                fixAgeSeconds?.let { put("staleAgeSeconds", JsonPrimitive(it.toString())) }
            }
        ) else null
    )
}
