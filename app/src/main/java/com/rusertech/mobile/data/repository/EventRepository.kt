package com.rusertech.mobile.data.repository

import android.content.Context
import com.rusertech.mobile.data.local.db.EventDao
import com.rusertech.mobile.data.local.db.EventEntity
import com.rusertech.mobile.data.local.db.LocationDao
import com.rusertech.mobile.data.local.prefs.UserPreferences
import com.rusertech.mobile.data.remote.api.HubRawPayload
import com.rusertech.mobile.data.remote.api.IngestMapper
import com.rusertech.mobile.data.remote.api.TrackingApi
import com.rusertech.mobile.data.remote.sync.SyncScheduler
import com.rusertech.mobile.domain.model.EventType
import com.rusertech.mobile.domain.model.UserIdentity
import com.rusertech.mobile.service.TrackingService
import com.rusertech.mobile.util.BatteryUtil
import com.rusertech.mobile.util.NetworkUtil
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
// OJO: jsonObject es una extensión del subpaquete .json — el comodín
// kotlinx.serialization.* NO la cubre (familia de bugs de imports).
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Los eventos mobile se envían como puntos de telemetría con el campo Code
 * seteado al código del evento (MOB_SOS, MOB_CHKPT, etc.).
 *
 * Política de posición (corrección de eventos 0,0):
 *  1. Hay fix de GPS → se usa tal cual.
 *  2. No hay fix pero Room tiene una posición previa → se usa esa, con
 *     `staleLocation: true` (y su antigüedad) en el metadata.
 *  3. No hay NINGUNA posición → el evento se persiste con `awaitingFix = true`
 *     y queda ENCOLADO: el sync no lo envía hasta que el primer fix real
 *     complete sus coordenadas. Jamás se manda un evento con lat/lng 0,0
 *     (un SOS en el Golfo de Guinea no le sirve a nadie).
 */
@Singleton
class EventRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dao: EventDao,
    private val locationDao: LocationDao,
    private val api: TrackingApi,
    private val networkUtil: NetworkUtil,
    private val prefs: UserPreferences
) {
    // Evita consultar Room en cada punto de GPS: solo hay que resolver algo
    // si de verdad se encoló un evento. null = desconocido (primer uso tras
    // reiniciar el proceso: hay que mirar la base una vez).
    @Volatile
    private var hasAwaitingFix: Boolean? = null

    /**
     * Persiste un evento MOB_ y lo despacha.
     *
     * [tripId] no tiene valor por defecto a propósito: cada llamada declara
     * explícitamente a qué viaje pertenece el evento (null solo en Tracking
     * Libre). Con un default, omitirlo compilaba sin aviso y el evento salía
     * sin TripId aunque hubiera un viaje activo, por lo que no llegaba a
     * trip_events.
     *
     * [onSaved] se invoca apenas el evento queda guardado en Room, ANTES del
     * envío inmediato (que puede tardar segundos con mala señal). Recibe con
     * qué posición quedó guardado ([SavedPosition]).
     */
    suspend fun createEvent(
        type: EventType,
        identity: UserIdentity,
        latitude: Double?,
        longitude: Double?,
        notes: String = "",
        metadata: Map<String, String> = emptyMap(),
        tripId: String?,
        onSaved: ((SavedPosition) -> Unit)? = null
    ): Long {
        // 0,0 exacto se trata como "sin fix": es el valor centinela que
        // producía el bug y no es una posición real de ningún vehículo de la
        // flota (0°N 0°E está en el océano).
        val hasFix = latitude != null && longitude != null &&
            !(latitude == 0.0 && longitude == 0.0)
        // 1.2.0: seguimiento libre con viaje asignado por la API; patente y
        // autorización de la fila (R1).
        val rowTripId = tripId ?: identity.freeTripId
        val rowPlate = identity.plate.ifBlank { null }
        val rowAuthorization = identity.authorizationId
        val rowDocument = identity.documentId.ifBlank { null }
        val rowDriverState = prefs.driverStateSnapshot()

        val entity: EventEntity
        var position = SavedPosition.CURRENT
        if (hasFix) {
            entity = EventEntity(
                type = type.code,
                latitude = latitude!!,
                longitude = longitude!!,
                timestamp = System.currentTimeMillis(),
                notes = notes,
                metadataJson = encodeMetadata(metadata),
                tripId = rowTripId,
                plate = rowPlate,
                authorizationId = rowAuthorization,
                documentId = rowDocument,
                driverState = rowDriverState
            )
        } else {
            val lastKnown = locationDao.getMostRecent()
            if (lastKnown != null) {
                // Última posición conocida + marca de posición vieja. La
                // antigüedad se mide desde el fix GPS, no desde la fila: un
                // heartbeat se guarda con la hora de emisión y reutiliza un
                // fix anterior. Si el servicio tiene en memoria un fix que
                // ya no es reciente, también cuenta: el evento se marca
                // viejo aunque la fila parezca nueva.
                val nowMs = System.currentTimeMillis()
                val roomAgeMs = lastKnown.fixTimeMs()?.let { nowMs - it }?.takeIf { it >= 0 }
                val memory = TrackingService.lastLocation.value
                val stale = staleMetadata(
                    roomAgeMs = roomAgeMs,
                    memoryAgeMs = memory?.let { TrackingService.fixAgeMs(it) },
                    memoryPresent = memory != null
                )
                if (stale.isNotEmpty()) position = SavedPosition.STALE
                entity = EventEntity(
                    type = type.code,
                    latitude = lastKnown.latitude,
                    longitude = lastKnown.longitude,
                    timestamp = System.currentTimeMillis(),
                    notes = notes,
                    metadataJson = encodeMetadata(metadata + stale),
                    tripId = rowTripId,
                    plate = rowPlate,
                    authorizationId = rowAuthorization,
                    documentId = rowDocument,
                    driverState = rowDriverState
                )
            } else {
                // Sin ninguna posición previa: encolar hasta el primer fix.
                val id = dao.insert(
                    EventEntity(
                        type = type.code,
                        latitude = 0.0,   // placeholder — NUNCA se envía así
                        longitude = 0.0,
                        timestamp = System.currentTimeMillis(),
                        notes = notes,
                        metadataJson = encodeMetadata(metadata + ("queuedUntilFix" to "true")),
                        tripId = rowTripId,
                        awaitingFix = true,
                        plate = rowPlate,
                        authorizationId = rowAuthorization,
                        documentId = rowDocument,
                        driverState = rowDriverState
                    )
                )
                hasAwaitingFix = true
                onSaved?.invoke(SavedPosition.AWAITING_FIX)
                return id
            }
        }

        val id = dao.insert(entity)
        onSaved?.invoke(position)
        if (identity.canSync) {
            // P-13: se agenda ANTES del envío inmediato. Si el proceso muere
            // con el envío colgado (mala señal, hasta ~90 s), el evento sale
            // igual apenas haya red. Si el envío sale, el trabajo no encuentra
            // nada pendiente (el servidor descarta un eventual duplicado).
            SyncScheduler.enqueueSyncNow(context, urgent = type == EventType.SOS)
            val sent = networkUtil.isOnline() && tryImmediateSend(identity, entity.copy(id = id))
            // Si este envío salió, la red y el servidor andan: lo que quedó en
            // cola de antes (por ejemplo, un SOS que esperaba el próximo
            // reintento) sale ya, sin esperar el backoff.
            if (sent && hasUnsentEvents()) SyncScheduler.enqueueSyncNow(context, urgent = true)
        }
        return id
    }

    /**
     * Llamar en cada fix de GPS (TrackingService ya lo hace): si hay eventos
     * encolados sin posición, los completa con este fix y los despacha.
     * Con el cache en memoria, el costo en el camino caliente es cero.
     */
    suspend fun onFixAvailable(identity: UserIdentity, latitude: Double, longitude: Double) {
        if (hasAwaitingFix == null) {
            hasAwaitingFix = dao.countAwaitingFix() > 0
        }
        if (hasAwaitingFix != true) return

        val resolved = dao.resolveAwaitingFix(latitude, longitude)
        // Desconocido: el próximo fix vuelve a mirar la base. Escribir false
        // acá podría pisar el true de un evento encolado en este instante.
        hasAwaitingFix = null
        if (resolved > 0 && identity.canSync) {
            // P-25: el SyncWorker periódico puede no existir (seguimiento
            // nunca iniciado en esta sesión) y tarda hasta 15 min. Se agenda
            // antes de enviar, por si el proceso muere durante el envío.
            // Urgente: lo que espera un fix es casi siempre un SOS.
            SyncScheduler.enqueueSyncNow(context, urgent = true)
            // Si otro envío tiene el candado, no se espera acá (este camino
            // lo llama el servicio por cada fix): el trabajo único lo cubre.
            if (networkUtil.isOnline() && !syncMutex.isLocked) syncPending(identity)
        }
    }

    /** true si quedan eventos listos para enviar (con posición) sin enviar. */
    suspend fun hasUnsentEvents(): Boolean = dao.getUnsynced(1).isNotEmpty()

    /** true si hay eventos guardados que esperan su primer fix de GPS. */
    suspend fun hasAwaitingFix(): Boolean = dao.countAwaitingFix() > 0

    /** true si hay un SOS guardado que espera su primer fix de GPS. */
    suspend fun hasAwaitingSos(): Boolean = dao.countAwaitingSos() > 0

    /** Ídem, observable. */
    fun observeSosAwaitingFix(): Flow<Boolean> = dao.observeAwaitingSos().map { it > 0 }

    /** P-34: creación del evento con posición más viejo sin enviar (null = ninguno). */
    fun observeOldestUnsent(): Flow<Long?> = dao.observeOldestUnsentTimestamp()

    /** Ídem, lectura única. */
    suspend fun oldestUnsent(): Long? = dao.getOldestUnsentTimestamp()

    // Un envío de la cola a la vez (SyncWorker periódico, trabajo único,
    // pulsación del SOS): sin esto, dos llamadas simultáneas suben el mismo
    // lote dos veces. El servidor descarta el duplicado, pero se paga en datos.
    private val syncMutex = Mutex()

    suspend fun syncPending(identity: UserIdentity): Result<Int> = runCatching {
        syncMutex.withLock { syncBatch(identity) }
    }.onFailure { if (it is CancellationException) throw it }

    private suspend fun syncBatch(identity: UserIdentity): Int {
        if (!identity.canSync) return 0
        if (identity.deviceActivated) return syncBatchToIngest()
        val pending = dao.getUnsynced(30)
        if (pending.isEmpty()) return 0

        // Enviar cada evento como un punto de telemetría con Code
        val driverState = prefs.driverStateSnapshot()
        // 1.2.0: un 422 con `index` descarta ese evento y el resto se reenvía
        // en el acto (tope: un reenvío por evento del lote).
        var batch = pending
        var resends = 0
        while (batch.isNotEmpty()) {
        val response = api.ingestBatch(identity.apiKeyHeader, batch.map { it.toHubPayload(identity, driverState) })
        when {
            response.isSuccessful -> {
                // Antes de marcar: la pantalla pasa de "sin enviar" a "salió
                // con demora" sin un instante intermedio sin aviso.
                noteDeliverySuccess(batch)
                dao.markSynced(batch.map { it.id })
                batch = emptyList()
            }
            // I4 — regla §3.1: un 422 NO se reintenta (mismo criterio que
            // telemetría y fotos): cuarentena del lote para no trabar la cola.
            // 1.2.0: con `index` se descarta solo ese evento (un SOS del mismo
            // lote no se pierde) y el resto se reenvía enseguida.
            response.code() == 422 -> {
                val index = com.rusertech.mobile.util.BatchError.invalidIndex(response.errorBody()?.string(), batch.size)
                val bad = if (index != null && resends < pending.size) listOf(batch[index]) else batch
                dao.markSynced(bad.map { it.id })
                android.util.Log.e(
                    "EventRepository",
                    "${bad.size} de ${batch.size} eventos DESCARTADOS por 422 (payload inválido para el backend). No se reintenta (§3.1)."
                )
                batch = batch - bad.toSet()
                resends++
            }
            // Error del servidor, 401 o 429: el Result sale en failure para
            // que el SyncWorker reintente con backoff (mismo criterio que la
            // cola de puntos). Sin esto, el trabajo único de un SOS diferido
            // terminaba en success y el SOS quedaba sin enviar.
            // 403: clave revocada por el operador. No tiene sentido
            // reintentar; el AuthInterceptor ya avisó para detener el
            // seguimiento.
            response.code() == 403 -> {
                response.errorBody()?.close()
                prefs.setEventSyncAuthFailed(true)
                throw AccessRevokedException()
            }
            response.code() == 401 -> {
                response.errorBody()?.close()
                prefs.setEventSyncAuthFailed(true)
                throw IllegalStateException("Sync de eventos falló con HTTP 401")
            }
            else -> {
                response.errorBody()?.close()
                throw IllegalStateException("Sync de eventos falló con HTTP ${response.code()}")
            }
        }
        }
        dao.purgeSynced(System.currentTimeMillis() - 7 * 86_400_000L)
        return pending.size
    }

    fun getRecent(): Flow<List<EventEntity>> = dao.getRecent()
    fun getUnsyncedCount(): Flow<Int> = dao.getUnsyncedCount()

    /**
     * true si el evento quedó enviado. Toma el mismo candado que la
     * sincronización, para que el trabajo único agendado antes de este envío
     * no suba el mismo evento otra vez, pero nunca lo espera:
     * - un SOS sale igual sin candado: un duplicado es preferible a demorarlo
     *   (la API anterior lo descartaba; el servidor propio, a confirmar en P-84);
     * - cualquier otro evento, con el candado ocupado, queda para el trabajo
     *   único ya agendado. Así el servicio no se frena detrás de un envío
     *   lento con mala señal.
     */
    private suspend fun tryImmediateSend(identity: UserIdentity, entity: EventEntity): Boolean {
        if (syncMutex.tryLock()) {
            try {
                return sendOne(identity, entity)
            } finally {
                syncMutex.unlock()
            }
        }
        return if (entity.type == EventType.SOS.code) sendOne(identity, entity) else false
    }

    /**
     * 1.3.0, servidor propio: los eventos van a `POST /ingest` con su
     * `eventID` ([IngestMapper.EVENT_IDS]). Los que todavía no tienen número
     * quedan en Room sin enviarse. Sin assetID no se manda nada.
     * 401/403 como en la API anterior; 400 no descarta: se prueba de a uno
     * para que un evento inválido no frene a un SOS del mismo lote, y los
     * rechazados quedan para el próximo ciclo.
     */
    private suspend fun syncBatchToIngest(): Int {
        val asset = prefs.assetId()?.toLongOrNull() ?: return 0
        dao.purgeSynced(System.currentTimeMillis() - 7 * 86_400_000L)
        val batch = dao.getUnsynced(30).filter { IngestMapper.eventId(it.type) != null }
        if (batch.isEmpty()) return 0
        val bat = BatteryUtil.getLevel(context).takeIf { it >= 0 }
        val response = api.ingestPoints(batch.map { it.toIngest(asset, bat) })
        if (response.isSuccessful) {
            noteDeliverySuccess(batch)
            dao.markSynced(batch.map { it.id })
            return batch.size
        }
        val code = response.code()
        response.errorBody()?.close()
        when (code) {
            403 -> { prefs.setEventSyncAuthFailed(true); throw AccessRevokedException() }
            401 -> { prefs.setEventSyncAuthFailed(true); throw IllegalStateException("Sync de eventos falló con HTTP 401") }
            400 -> {
                var sent = 0
                for (event in batch) {
                    val r = api.ingestPoints(listOf(event.toIngest(asset, bat)))
                    r.errorBody()?.close()
                    if (r.isSuccessful) {
                        noteDeliverySuccess(listOf(event))
                        dao.markSynced(listOf(event.id))
                        sent++
                    } else if (r.code() != 400) {
                        throw IllegalStateException("Sync de eventos falló con HTTP ${r.code()}")
                    }
                }
                android.util.Log.e("EventRepository", "/ingest rechazó con 400 ${batch.size - sent} de ${batch.size} eventos: quedan en Room")
                throw IllegalStateException("Sync de eventos: ${batch.size - sent} rechazados con HTTP 400")
            }
            else -> throw IllegalStateException("Sync de eventos falló con HTTP $code")
        }
    }

    private fun EventEntity.toIngest(asset: Long, bat: Int?) = IngestMapper.event(
        assetId = asset,
        eventId = IngestMapper.eventId(type) ?: IngestMapper.EVENT_POSITION,
        timeMs = timestamp,
        latitude = latitude,
        longitude = longitude,
        batteryPct = bat
    )

    private suspend fun sendOne(identity: UserIdentity, entity: EventEntity): Boolean {
        if (identity.deviceActivated) return sendOneToIngest(entity)
        return sendOneLegacy(identity, entity)
    }

    private suspend fun sendOneToIngest(entity: EventEntity): Boolean =
        try {
            val asset = prefs.assetId()?.toLongOrNull()
            if (asset == null || IngestMapper.eventId(entity.type) == null) {
                false
            } else {
                val bat = BatteryUtil.getLevel(context).takeIf { it >= 0 }
                val resp = api.ingestPoints(listOf(entity.toIngest(asset, bat)))
                resp.errorBody()?.close()
                if (resp.isSuccessful) {
                    noteDeliverySuccess(listOf(entity))
                    dao.markSynced(listOf(entity.id))
                }
                resp.isSuccessful
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false // lo reintenta la sincronización
        }

    private suspend fun sendOneLegacy(identity: UserIdentity, entity: EventEntity): Boolean =
        try {
            val driverState = prefs.driverStateSnapshot()
            val resp = api.ingest(identity.apiKeyHeader, entity.toHubPayload(identity, driverState))
            if (resp.isSuccessful) {
                noteDeliverySuccess(listOf(entity))
                dao.markSynced(listOf(entity.id))
            } else {
                resp.errorBody()?.close()
            }
            resp.isSuccessful
        } catch (_: Exception) {
            false // lo reintenta la sincronización
        }

    /**
     * P-34: con un envío exitoso (2xx), borra la marca de clave rechazada y
     * anota una entrega atrasada. Corre justo antes de marcar los eventos
     * como enviados y nunca lanza: si falla, el envío sigue contando como
     * exitoso y los eventos se marcan igual.
     */
    private suspend fun noteDeliverySuccess(sent: List<EventEntity>) {
        try {
            prefs.setEventSyncAuthFailed(false)
            noteLateDelivery(sent)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("EventRepository", "No se pudo anotar el estado del envío (P-34)", e)
        }
    }

    /**
     * P-34: marca la entrega atrasada que prueba que el sistema cerró la app
     * con algo pendiente. Se marca solo si, a la vez:
     * - un evento enviado se creó antes de que arrancara este proceso y tiene
     *   más de [UNSENT_STUCK_MS];
     * - el proceso tiene menos de [LATE_DELIVERY_PROCESS_WINDOW_MS]: el envío
     *   salió apenas arrancó, no cuando volvió la red más tarde;
     * - la app está en pantalla: la abrió el conductor. Si el proceso lo
     *   arrancó el sistema en segundo plano (WorkManager con el inicio
     *   automático activo, o el servicio reiniciado), el ajuste funciona.
     */
    private suspend fun noteLateDelivery(sent: List<EventEntity>) {
        val now = System.currentTimeMillis()
        val processAgeMs = android.os.SystemClock.elapsedRealtime() -
            android.os.Process.getStartElapsedRealtime()
        if (processAgeMs > LATE_DELIVERY_PROCESS_WINDOW_MS) return
        val processStartedAt = now - processAgeMs
        if (sent.none { it.timestamp < processStartedAt && now - it.timestamp > UNSENT_STUCK_MS }) return
        val info = android.app.ActivityManager.RunningAppProcessInfo()
        android.app.ActivityManager.getMyMemoryState(info)
        if (info.importance > android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND) return
        prefs.setLateDeliveryAt(now)
    }

    /** La API respondió 403 al sincronizar: la clave fue revocada. */
    class AccessRevokedException : IllegalStateException("Clave revocada (HTTP 403)")

    /** Con qué posición quedó guardado un evento manual. */
    enum class SavedPosition {
        /** Fix reciente, o último punto guardado de hasta [TrackingService.FRESH_FIX_MAX_AGE_MS]. */
        CURRENT,
        /** Último punto guardado, más viejo: el evento lleva staleLocation. */
        STALE,
        /** Sin ninguna posición: en cola hasta el primer fix. */
        AWAITING_FIX
    }

    companion object {
        /** P-34: antigüedad a partir de la cual un evento sin enviar se considera trabado. */
        const val UNSENT_STUCK_MS = 3 * 60_000L

        /** P-34: ventana desde el arranque del proceso para marcar una entrega atrasada. */
        const val LATE_DELIVERY_PROCESS_WINDOW_MS = 2 * 60_000L

        /**
         * Marca de posición vieja para un evento que sale con el último punto
         * guardado.
         *
         * - [roomAgeMs]: antigüedad del fix de ese punto, con el reloj del
         *   teléfono; null si no se conoce (reloj detrás de la hora GPS, o
         *   heartbeat sin antigüedad).
         * - [memoryAgeMs]: antigüedad, con el reloj monotónico, del último fix
         *   que tiene el servicio en memoria; [memoryPresent] indica si hay
         *   uno (aunque su antigüedad no se pueda calcular).
         *
         * Reglas:
         * - Sin fix en memoria (servicio recién reiniciado o detenido) y punto
         *   de hasta [TrackingService.FRESH_FIX_MAX_AGE_MS]: sin marca.
         * - Con un fix en memoria: el evento llegó acá porque ese fix ya no es
         *   reciente, así que se marca siempre viejo, con la mayor de las dos
         *   antigüedades.
         * - Más viejo: staleLocation + staleAgeSeconds.
         * - Antigüedad desconocida: staleLocation sin staleAgeSeconds, antes
         *   que informar un número falso.
         */
        internal fun staleMetadata(
            roomAgeMs: Long?,
            memoryAgeMs: Long? = null,
            memoryPresent: Boolean = false
        ): Map<String, String> {
            val ageMs = listOfNotNull(roomAgeMs, memoryAgeMs).maxOrNull()
                ?: return mapOf("staleLocation" to "true")
            if (!memoryPresent && ageMs <= TrackingService.FRESH_FIX_MAX_AGE_MS) return emptyMap()
            return mapOf(
                "staleLocation" to "true",
                "staleAgeSeconds" to (ageMs / 1000).toString()
            )
        }
    }

    private fun encodeMetadata(metadata: Map<String, String>): String =
        kotlinx.serialization.json.Json.encodeToString(
            kotlinx.serialization.serializer(), metadata
        )

    /** Convierte un EventEntity al formato HubRawPayload con el Code del evento. */
    private fun EventEntity.toHubPayload(identity: UserIdentity, driverState: String?) = HubRawPayload(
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
        speed = 0.0,
        course = 0.0,
        ignition = 1,
        // Nivel de batería REAL al momento del envío —
        // "le queda 8 %" es información accionable para el operador.
        // (Nivel de envío, no de captura: EventEntity no tiene columna de
        // batería y no amerita una migración; el desfasaje típico es de
        // minutos y el dato sigue siendo operativamente útil.)
        battery = BatteryUtil.getLevel(context).takeIf { it >= 0 },
        code = type,  // MOB_SOS, MOB_CHKPT, MOB_COMM, MOB_INCIDENT, etc.
        shipment = if (notes.isNotBlank()) notes else null,  // Notas van en Shipment
        tripId = tripId,
        authorizationId = authorizationId,
        driverState = this.driverState ?: driverState,
        // La metadata que la UI captura viaja como objeto JSON real
        // dentro de raw_payload (ver la decisión documentada en HubRawPayload).
        meta = parseMetadata(metadataJson)
    )

    /** Room guarda la metadata como string JSON; el payload la lleva como objeto. */
    private fun parseMetadata(metadataJson: String): JsonObject? {
        if (metadataJson.isBlank() || metadataJson == "{}") return null
        return runCatching { Json.parseToJsonElement(metadataJson).jsonObject }.getOrNull()
    }
}
