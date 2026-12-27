package com.rusertech.mobile.data.repository

import com.rusertech.mobile.data.local.db.LocationDao
import com.rusertech.mobile.data.local.db.LocationEntity
import com.rusertech.mobile.data.local.prefs.UserPreferences
import com.rusertech.mobile.data.remote.api.HubRawPayload
import com.rusertech.mobile.data.remote.api.TrackingApi
import com.rusertech.mobile.domain.model.LocationPoint
import com.rusertech.mobile.domain.model.UserIdentity
import com.rusertech.mobile.util.NetworkUtil
import kotlinx.coroutines.flow.Flow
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
    private val prefs: UserPreferences,
    private val ingestSender: IngestSender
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
     * 1.3.0, servidor propio: todo lo pendiente sale en un lote a
     * `POST /ingest` ([IngestSender]). Lo de abajo es la API anterior.
     */
    suspend fun syncPending(identity: UserIdentity): Result<Int> = runCatching {
        if (!identity.canSync) return@runCatching 0
        if (identity.deviceActivated) return@runCatching ingestSender.sendAll()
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

    private suspend fun tryImmediateSend(identity: UserIdentity, entity: LocationEntity) {
        if (identity.deviceActivated) {
            // El punto sale con todo lo pendiente, en un lote, en segundo
            // plano: el ciclo del GPS no espera la subida.
            ingestSender.requestSend()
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
