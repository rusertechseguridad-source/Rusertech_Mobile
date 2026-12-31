package com.rusertech.mobile.data.repository

import android.content.Context
import com.rusertech.mobile.data.local.db.EventDao
import com.rusertech.mobile.data.local.db.EventEntity
import com.rusertech.mobile.data.local.db.LocationDao
import com.rusertech.mobile.data.local.prefs.UserPreferences
import com.rusertech.mobile.data.remote.sync.SyncScheduler
import com.rusertech.mobile.domain.model.EventType
import com.rusertech.mobile.domain.model.UserIdentity
import com.rusertech.mobile.service.TrackingService
import com.rusertech.mobile.util.BatteryUtil
import com.rusertech.mobile.util.NetworkUtil
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.CancellationException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Eventos de la app (MOB_SOS, MOB_CHKPT, etc.): se guardan primero en el
 * teléfono y salen por `/ingest` ([IngestSender]).
 *
 * Política de posición (nunca un 0,0 inventado):
 *  1. Hay fix de GPS → se usa tal cual.
 *  2. No hay fix pero Room tiene una posición previa → se usa esa, con
 *     `staleLocation: true` (y su antigüedad) en el metadata y en `posAge`.
 *  3. No hay NINGUNA posición → el evento sale igual, sin `lat`/`lon`
 *     (Gustavo y Matías, 26/12/2026: un SOS no espera al GPS). Si el primer
 *     fix llega antes de que salga, se completa.
 */
@Singleton
class EventRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dao: EventDao,
    private val locationDao: LocationDao,
    private val store: RecordStore,
    private val networkUtil: NetworkUtil,
    private val prefs: UserPreferences,
    private val ingestSender: IngestSender
) {
    // Evita consultar Room en cada punto de GPS: solo hay que resolver algo
    // si de verdad se guardó un evento sin posición. null = desconocido
    // (primer uso tras reiniciar el proceso: hay que mirar la base una vez).
    @Volatile
    private var hasAwaitingFix: Boolean? = null

    /**
     * Hay un SOS que salió sin la posición actual: la primera que llegue se
     * registra en el acto, sin esperar al timer de 30 s. null = desconocido
     * (proceso recién iniciado).
     */
    @Volatile
    private var sosNeedsPosition: Boolean? = null

    /** Ver [sosNeedsPosition]; se da por cumplido con [onPositionRecorded]. */
    suspend fun sosNeedsPosition(): Boolean =
        sosNeedsPosition ?: (dao.sosWithoutPosition() != null).also { sosNeedsPosition = it }

    /** Se registró una posición real para el servidor. */
    fun onPositionRecorded() { sosNeedsPosition = false }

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
        val now = System.currentTimeMillis()
        var meta = metadata
        var position = SavedPosition.CURRENT
        val lat: Double?
        val lon: Double?
        val ageSeconds: Long?
        if (hasFix) {
            lat = latitude
            lon = longitude
            ageSeconds = TrackingService.lastFixAgeSeconds() ?: 0L
        } else {
            val lastKnown = locationDao.getMostRecent(prefs.lastForeignPositionId())
            if (lastKnown != null) {
                // Última posición conocida + marca de posición vieja. La
                // antigüedad se mide desde el fix GPS, no desde la fila: un
                // heartbeat se guarda con la hora de emisión y reutiliza un
                // fix anterior. Si el servicio tiene en memoria un fix que
                // ya no es reciente, también cuenta: el evento se marca
                // viejo aunque la fila parezca nueva.
                val roomAgeMs = lastKnown.fixTimeMs()?.let { now - it }?.takeIf { it >= 0 }
                val memory = TrackingService.lastLocation.value
                val memoryAgeMs = memory?.let { TrackingService.fixAgeMs(it) }
                val stale = staleMetadata(roomAgeMs, memoryAgeMs, memoryPresent = memory != null)
                if (stale.isNotEmpty()) position = SavedPosition.STALE
                meta = metadata + stale
                lat = lastKnown.latitude
                lon = lastKnown.longitude
                ageSeconds = listOfNotNull(roomAgeMs, memoryAgeMs).maxOrNull()?.div(1000)
            } else {
                position = SavedPosition.NONE
                meta = metadata + ("queuedUntilFix" to "true")
                lat = null
                lon = null
                ageSeconds = null
            }
        }

        val entity = store.saveEvent(
            EventEntity(
                type = type.code,
                latitude = lat ?: 0.0,   // sin posición: relleno local, no se envía
                longitude = lon ?: 0.0,
                timestamp = now,
                notes = notes,
                metadataJson = encodeMetadata(meta),
                // 1.2.0: patente y autorización de la fila (R1).
                tripId = tripId ?: identity.freeTripId,
                awaitingFix = position == SavedPosition.NONE,
                plate = identity.plate.ifBlank { null },
                authorizationId = identity.authorizationId,
                documentId = identity.documentId.ifBlank { null },
                driverState = prefs.driverStateSnapshot()
            ),
            fixAgeSeconds = ageSeconds,
            batteryPct = BatteryUtil.getLevel(context)
        )
        if (position == SavedPosition.NONE) hasAwaitingFix = true
        if (type == EventType.SOS && position != SavedPosition.CURRENT) sosNeedsPosition = true
        // El evento ya es un registro: la cuenta de 30 s vuelve a empezar.
        if (entity.queueId != null) TrackingService.onEventRecorded()
        onSaved?.invoke(position)
        if (identity.deviceActivated) {
            // P-13: se agenda ANTES del envío. Si el proceso muere con el
            // envío colgado (mala señal), el evento sale igual apenas haya
            // red. Si el envío sale, el trabajo no encuentra nada pendiente.
            val urgent = type == EventType.SOS
            SyncScheduler.enqueueSyncNow(context, urgent = urgent, delayMs = if (urgent) 0L else BACKUP_SYNC_DELAY_MS)
            // El SOS sale primero y solo; el resto de la cola va después, en
            // segundo plano, sin frenar a quien creó el evento.
            val queueId = entity.queueId
            if (urgent && queueId != null && networkUtil.isOnline()) {
                // Ya está guardado: un error al enviarlo no puede mostrarse
                // como "no se guardó". Queda en la cola.
                try {
                    ingestSender.sendUrgent(queueId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    android.util.Log.w("EventRepository", "El SOS no salió en el acto: queda en la cola", e)
                }
            }
            ingestSender.requestSend()
        }
        return entity.id
    }

    /**
     * Llamar en cada fix de GPS (TrackingService ya lo hace): completa los
     * eventos guardados sin posición. Con el cache en memoria, el costo en el
     * camino caliente es cero.
     */
    suspend fun onFixAvailable(identity: UserIdentity, latitude: Double, longitude: Double) {
        if (hasAwaitingFix == null) {
            hasAwaitingFix = dao.countAwaitingFix() > 0
        }
        if (hasAwaitingFix != true) return

        val queueIds = store.resolveAwaitingFix(latitude, longitude)
        // Desconocido: el próximo fix vuelve a mirar la base. Escribir false
        // acá podría pisar el true de un evento guardado en este instante.
        hasAwaitingFix = null
        if (identity.deviceActivated) ingestSender.retryNow(queueIds)
    }

    /** true si quedan eventos sin enviar. */
    suspend fun hasUnsentEvents(): Boolean = dao.getUnsynced(1).isNotEmpty()

    /** true si hay eventos guardados sin posición. */
    suspend fun hasAwaitingFix(): Boolean = dao.countAwaitingFix() > 0

    /** Estado de los SOS sin ubicación; null = ninguno, o ya se mandó una posición. */
    enum class SosWithoutPosition { UNSENT, SENT }

    private fun sosState(minSynced: Int?) = when (minSynced) {
        null -> null
        0 -> SosWithoutPosition.UNSENT
        else -> SosWithoutPosition.SENT
    }

    suspend fun sosWithoutPosition(): SosWithoutPosition? = sosState(dao.sosWithoutPosition())

    /** Ídem, observable; en custodia, nunca: lo delataría en pantalla. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun observeSosWithoutPosition(): Flow<SosWithoutPosition?> = prefs.driverProfile.flatMapLatest { profile ->
        if (profile == "custody") flowOf(null) else dao.observeSosWithoutPosition().map { sosState(it) }
    }

    /**
     * P-34: creación del evento más viejo sin enviar (null = ninguno). En
     * custodia no cuenta los SOS: un aviso en pantalla los delataría.
     */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun observeOldestUnsent(): Flow<Long?> = prefs.driverProfile.flatMapLatest { profile ->
        if (profile == "custody") dao.observeOldestUnsentVisible() else dao.observeOldestUnsentTimestamp()
    }

    /** Limpieza de lo ya enviado, sin necesidad de sesión. */
    suspend fun purgeSent() = ingestSender.purgeIfDue()

    /** Ídem, lectura única. */
    suspend fun oldestUnsent(): Long? = dao.getOldestUnsentTimestamp()

    /** Envía todo lo pendiente ([IngestSender]). */
    suspend fun syncPending(identity: UserIdentity): Result<Int> = runCatching {
        if (identity.deviceActivated) ingestSender.sendAll() else 0
    }.onFailure { if (it is CancellationException) throw it }

    fun getRecent(): Flow<List<EventEntity>> = dao.getRecent()
    fun getUnsyncedCount(): Flow<Int> = dao.getUnsyncedCount()

    /** SOS sin enviar. */
    fun observeUnsentSosCount(): Flow<Int> = dao.observeUnsentSosCount()

    /** La API respondió 403 al sincronizar: la clave fue revocada. */
    class AccessRevokedException : IllegalStateException("Clave revocada (HTTP 403)")

    /** Con qué posición quedó guardado un evento manual. */
    enum class SavedPosition {
        /** Fix reciente, o último punto guardado de hasta [TrackingService.FRESH_FIX_MAX_AGE_MS]. */
        CURRENT,
        /** Último punto guardado, más viejo: el evento lleva staleLocation. */
        STALE,
        /** Sin ninguna posición: sale igual, sin ubicación. */
        NONE
    }

    companion object {
        /** Respaldo de un evento común: corre después del timer de despacho. */
        private const val BACKUP_SYNC_DELAY_MS = 10_000L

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
}
