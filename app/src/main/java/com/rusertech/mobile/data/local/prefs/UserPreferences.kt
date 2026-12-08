package com.rusertech.mobile.data.local.prefs

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.rusertech.mobile.data.remote.api.OperationalConfigDto
import com.rusertech.mobile.domain.model.OperationalConfig
import com.rusertech.mobile.domain.model.UserIdentity
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.dataStore by preferencesDataStore(name = "rusertech_prefs")

@Singleton
class UserPreferences @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private object Keys {
        val DOCUMENT_ID = stringPreferencesKey("document_id")
        val PLATE = stringPreferencesKey("plate")
        val ACTIVATION_CODE = stringPreferencesKey("activation_code")
        val AVL_USER_CODE = stringPreferencesKey("avl_user_code")
        val API_KEY = stringPreferencesKey("api_key")
        val IS_TRACKING = booleanPreferencesKey("is_tracking")
        val TRIP_ID = stringPreferencesKey("trip_id")
        val TRIP_ORIGIN = stringPreferencesKey("trip_origin")
        val TRIP_DESTINATION = stringPreferencesKey("trip_destination")
        val TRIP_CARGO = stringPreferencesKey("trip_cargo")
        val TRIP_STARTED_AT = androidx.datastore.preferences.core.longPreferencesKey("trip_started_at")
        // FIX-2: cierre de viaje pendiente de confirmar contra el backend
        // (el conductor terminó offline; SyncWorker reintenta hasta 2xx/404/409).
        val PENDING_TRIP_CLOSE = stringPreferencesKey("pending_trip_close")
        // FIX-10: estado operativo del conductor (en_route / stopped_*).
        // Sobrevive a reinicios y reboots.
        val DRIVER_STATE = stringPreferencesKey("driver_state")
        // I7: el conductor pidió no volver a ver el diálogo de configuración OEM.
        val OEM_SETUP_DISMISSED = booleanPreferencesKey("oem_setup_dismissed")
        // P-34: el último envío de eventos fue rechazado por la clave (401 o
        // 403). Persistido: sobrevive a que el sistema cierre la app.
        val EVENT_SYNC_AUTH_FAILED = booleanPreferencesKey("event_sync_auth_failed")
        // P-34: hora en que salió un evento atrasado justo después de que el
        // conductor abrió la app (prueba de que el sistema la había cerrado).
        val LATE_DELIVERY_AT = androidx.datastore.preferences.core.longPreferencesKey("late_delivery_at")
        // Cierre de sesión de rastro: al detener el tracking, el mapa deja de
        // dibujar todo lo anterior a este instante. Solo presentación local.
        val TRAIL_CLEARED_AT = androidx.datastore.preferences.core.longPreferencesKey("trail_cleared_at")
        // Configuración operativa remota (llega en el login, por tenant).
        // Solo se guardan los valores que el backend envió; lo ausente se
        // resuelve con los defaults de OperationalConfig al leer.
        val OP_HEARTBEAT_MIN = intPreferencesKey("op_heartbeat_interval_minutes")
        val OP_STOP_THRESHOLD_MIN = intPreferencesKey("op_stop_threshold_minutes")
        val OP_INTERVAL_MOVING_S = intPreferencesKey("op_interval_moving_seconds")
        val OP_INTERVAL_IDLE_S = intPreferencesKey("op_interval_idle_seconds")
        val OP_MIN_DISPLACEMENT_M = floatPreferencesKey("op_min_displacement_meters")
        val OP_MAX_ACCURACY_M = floatPreferencesKey("op_max_accuracy_meters")
        val OP_AUTO_RESUME_MIN = intPreferencesKey("op_auto_resume_minutes")
    }

    val userIdentity: Flow<UserIdentity?> = context.dataStore.data.map { prefs ->
        val doc = prefs[Keys.DOCUMENT_ID]
        val plate = prefs[Keys.PLATE]
        val actCode = prefs[Keys.ACTIVATION_CODE] ?: ""
        val avlCode = prefs[Keys.AVL_USER_CODE] ?: ""
        val apiKey = prefs[Keys.API_KEY] ?: ""
        if (!doc.isNullOrBlank() && !plate.isNullOrBlank())
            UserIdentity(doc, plate, actCode, avlCode, apiKey) else null
    }

    val isTracking: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[Keys.IS_TRACKING] ?: false
    }

    val activeTrip: Flow<ActiveTrip?> = context.dataStore.data.map { prefs ->
        val tripId = prefs[Keys.TRIP_ID]
        if (!tripId.isNullOrBlank()) {
            ActiveTrip(
                tripId = tripId,
                origin = prefs[Keys.TRIP_ORIGIN] ?: "",
                destination = prefs[Keys.TRIP_DESTINATION] ?: "",
                cargoType = prefs[Keys.TRIP_CARGO] ?: "",
                startedAt = prefs[Keys.TRIP_STARTED_AT] ?: 0L
            )
        } else null
    }

    suspend fun saveIdentity(documentId: String, plate: String, activationCode: String, avlUserCode: String, apiKey: String) {
        context.dataStore.edit { prefs ->
            prefs[Keys.DOCUMENT_ID] = documentId.trim()
            prefs[Keys.PLATE] = plate.trim().uppercase()
            prefs[Keys.ACTIVATION_CODE] = activationCode.trim().uppercase()
            prefs[Keys.AVL_USER_CODE] = avlUserCode.trim()
            prefs[Keys.API_KEY] = apiKey.trim()
        }
    }

    suspend fun setTracking(active: Boolean) {
        context.dataStore.edit { it[Keys.IS_TRACKING] = active }
    }

    suspend fun setActiveTrip(trip: ActiveTrip?) {
        context.dataStore.edit { prefs ->
            if (trip != null) {
                prefs[Keys.TRIP_ID] = trip.tripId
                prefs[Keys.TRIP_ORIGIN] = trip.origin
                prefs[Keys.TRIP_DESTINATION] = trip.destination
                prefs[Keys.TRIP_CARGO] = trip.cargoType
                prefs[Keys.TRIP_STARTED_AT] = trip.startedAt
            } else {
                prefs.remove(Keys.TRIP_ID)
                prefs.remove(Keys.TRIP_ORIGIN)
                prefs.remove(Keys.TRIP_DESTINATION)
                prefs.remove(Keys.TRIP_CARGO)
                prefs.remove(Keys.TRIP_STARTED_AT)
            }
        }
    }

    suspend fun clearActiveTrip() = setActiveTrip(null)

    // ------------------------------------------------------------------
    // FIX-2: cierre de viaje pendiente
    // ------------------------------------------------------------------

    suspend fun setPendingTripClose(tripId: String?) {
        context.dataStore.edit { prefs ->
            if (tripId != null) prefs[Keys.PENDING_TRIP_CLOSE] = tripId
            else prefs.remove(Keys.PENDING_TRIP_CLOSE)
        }
    }

    suspend fun pendingTripCloseSnapshot(): String? =
        context.dataStore.data.map { it[Keys.PENDING_TRIP_CLOSE] }.first()

    // ------------------------------------------------------------------
    // FIX-10: estado operativo del conductor
    // ------------------------------------------------------------------

    /** Valor crudo (en_route / stopped_*), null si no hay estado declarado. */
    val driverState: Flow<String?> = context.dataStore.data.map { it[Keys.DRIVER_STATE] }

    suspend fun setDriverState(state: String?) {
        context.dataStore.edit { prefs ->
            if (state != null) prefs[Keys.DRIVER_STATE] = state
            else prefs.remove(Keys.DRIVER_STATE)
        }
    }

    suspend fun driverStateSnapshot(): String? = driverState.first()

    // ------------------------------------------------------------------
    // I7: diálogo de configuración OEM (Xiaomi/Samsung/etc.)
    // ------------------------------------------------------------------

    val oemSetupDismissed: Flow<Boolean> =
        context.dataStore.data.map { it[Keys.OEM_SETUP_DISMISSED] ?: false }

    suspend fun setOemSetupDismissed() {
        context.dataStore.edit { it[Keys.OEM_SETUP_DISMISSED] = true }
    }

    val eventSyncAuthFailed: Flow<Boolean> =
        context.dataStore.data.map { it[Keys.EVENT_SYNC_AUTH_FAILED] ?: false }

    /** Sin cambio de valor, DataStore no reescribe el archivo. */
    suspend fun setEventSyncAuthFailed(failed: Boolean) {
        context.dataStore.edit {
            if (failed) it[Keys.EVENT_SYNC_AUTH_FAILED] = true else it.remove(Keys.EVENT_SYNC_AUTH_FAILED)
        }
    }

    val lateDeliveryAt: Flow<Long?> =
        context.dataStore.data.map { it[Keys.LATE_DELIVERY_AT] }

    /** null borra la marca (el conductor cerró el aviso). */
    suspend fun setLateDeliveryAt(at: Long?) {
        context.dataStore.edit {
            if (at != null) it[Keys.LATE_DELIVERY_AT] = at else it.remove(Keys.LATE_DELIVERY_AT)
        }
    }

    // ------------------------------------------------------------------
    // Cierre de sesión de rastro
    // ------------------------------------------------------------------

    /** Instante del último cierre de sesión de rastro (0 = nunca se cerró). */
    val trailClearedAt: Flow<Long> =
        context.dataStore.data.map { it[Keys.TRAIL_CLEARED_AT] ?: 0L }

    suspend fun setTrailClearedAt(timestamp: Long) {
        context.dataStore.edit { it[Keys.TRAIL_CLEARED_AT] = timestamp }
    }

    // ------------------------------------------------------------------
    // Configuración operativa remota
    // ------------------------------------------------------------------

    /**
     * Configuración operativa efectiva: lo que envió el backend en el último
     * login, completado con los defaults de [OperationalConfig] para todo lo
     * que no envió. Si nunca llegó nada, es exactamente el default completo.
     */
    val operationalConfig: Flow<OperationalConfig> = context.dataStore.data.map { prefs ->
        val d = OperationalConfig()
        OperationalConfig(
            heartbeatIntervalMinutes = prefs[Keys.OP_HEARTBEAT_MIN] ?: d.heartbeatIntervalMinutes,
            stopThresholdMinutes = prefs[Keys.OP_STOP_THRESHOLD_MIN] ?: d.stopThresholdMinutes,
            intervalMovingSeconds = prefs[Keys.OP_INTERVAL_MOVING_S] ?: d.intervalMovingSeconds,
            intervalIdleSeconds = prefs[Keys.OP_INTERVAL_IDLE_S] ?: d.intervalIdleSeconds,
            minDisplacementMeters = prefs[Keys.OP_MIN_DISPLACEMENT_M] ?: d.minDisplacementMeters,
            maxAccuracyMeters = prefs[Keys.OP_MAX_ACCURACY_M] ?: d.maxAccuracyMeters,
            autoResumeMinutes = prefs[Keys.OP_AUTO_RESUME_MIN] ?: d.autoResumeMinutes,
        )
    }

    suspend fun operationalConfigSnapshot(): OperationalConfig = operationalConfig.first()

    /**
     * Persiste la configuración recibida en el login. Cada login pisa la
     * anterior por completo: primero se borran todas las claves op_* y después
     * se guardan solo los campos presentes — así un campo que el backend dejó
     * de enviar vuelve al default en lugar de quedar congelado en un valor
     * viejo. Valores fuera de rango se descartan (queda el default): una fila
     * mal cargada en la base no puede dejar el tracking sin muestreo.
     */
    suspend fun saveOperationalConfig(dto: OperationalConfigDto?) {
        context.dataStore.edit { prefs ->
            prefs.remove(Keys.OP_HEARTBEAT_MIN)
            prefs.remove(Keys.OP_STOP_THRESHOLD_MIN)
            prefs.remove(Keys.OP_INTERVAL_MOVING_S)
            prefs.remove(Keys.OP_INTERVAL_IDLE_S)
            prefs.remove(Keys.OP_MIN_DISPLACEMENT_M)
            prefs.remove(Keys.OP_MAX_ACCURACY_M)
            prefs.remove(Keys.OP_AUTO_RESUME_MIN)
            if (dto == null) return@edit
            dto.heartbeatIntervalMinutes?.takeIf { it in 1..120 }
                ?.let { prefs[Keys.OP_HEARTBEAT_MIN] = it }
            dto.stopThresholdMinutes?.takeIf { it in 1..120 }
                ?.let { prefs[Keys.OP_STOP_THRESHOLD_MIN] = it }
            dto.intervalMovingSeconds?.takeIf { it in 1..300 }
                ?.let { prefs[Keys.OP_INTERVAL_MOVING_S] = it }
            dto.intervalIdleSeconds?.takeIf { it in 1..600 }
                ?.let { prefs[Keys.OP_INTERVAL_IDLE_S] = it }
            dto.minDisplacementMeters?.takeIf { it in 0f..500f }
                ?.let { prefs[Keys.OP_MIN_DISPLACEMENT_M] = it }
            dto.maxAccuracyMeters?.takeIf { it in 5f..1000f }
                ?.let { prefs[Keys.OP_MAX_ACCURACY_M] = it }
            dto.autoResumeMinutes?.takeIf { it in 1..60 }
                ?.let { prefs[Keys.OP_AUTO_RESUME_MIN] = it }
        }
    }

    suspend fun snapshot(): UserIdentity? = userIdentity.first()
    suspend fun isTrackingSnapshot(): Boolean = isTracking.first()

    suspend fun clear() { context.dataStore.edit { it.clear() } }
}

data class ActiveTrip(
    val tripId: String,
    val origin: String,
    val destination: String,
    val cargoType: String,
    val startedAt: Long
)
