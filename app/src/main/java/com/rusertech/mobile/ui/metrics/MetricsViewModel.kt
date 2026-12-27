package com.rusertech.mobile.ui.metrics

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.LocationManager
import android.os.BatteryManager
import androidx.core.app.NotificationManagerCompat
import androidx.core.location.LocationManagerCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rusertech.mobile.data.local.db.QueueDao
import com.rusertech.mobile.domain.model.OperationalConfig
import com.rusertech.mobile.service.TrackingService
import com.rusertech.mobile.data.local.db.EventDao
import com.rusertech.mobile.data.local.db.LocationDao
import com.rusertech.mobile.data.local.db.TypeCount
import com.rusertech.mobile.data.local.prefs.UserPreferences
import com.rusertech.mobile.domain.model.EventType
import com.rusertech.mobile.ui.common.PermissionHandler
import com.rusertech.mobile.util.BatteryOptimizationUtil
import com.rusertech.mobile.util.BatteryUtil
import com.rusertech.mobile.util.DataUsage
import com.rusertech.mobile.util.NetworkUtil
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

/** Estado de los chequeos del teléfono (semáforo). */
data class PhoneChecks(
    val gpsOn: Boolean,
    val online: Boolean,
    val locationPermission: Boolean,
    /** Solo la ubicación aproximada está permitida. */
    val coarseOnly: Boolean,
    val backgroundPermission: Boolean,
    val batteryPct: Int,
    val charging: Boolean,
    val batteryUnrestricted: Boolean,
    val notifications: Boolean,
    /** Desde cuándo hay red, medido con la pantalla abierta; null = sin red. */
    val onlineSince: Long? = null
)

/** Métricas del recorrido en curso. */
data class TripMetrics(
    val averageSpeedKmh: Int?,
    /** Máxima con buena precisión de GPS. */
    val maxSpeedKmh: Int? = null,
    /** Mínima en movimiento (detenido sería siempre 0). */
    val minSpeedKmh: Int? = null,
    val points: Int,
    val events: List<TypeCount>
)

/** Lo que falta enviar al servidor. */
data class PendingData(val points: Int, val events: Int, val photos: Int) {
    val total: Int get() = points + events + photos
}

/**
 * Pantalla "Métricas & Verificaciones": todo sale del teléfono (Room y el
 * estado del sistema), no se consulta al servidor. Las métricas son del
 * recorrido en curso (autorización abierta); sin recorrido, de lo que haya
 * guardado.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class MetricsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val locationDao: LocationDao,
    eventDao: EventDao,
    queueDao: QueueDao,
    private val prefs: UserPreferences,
    private val networkUtil: NetworkUtil
) : ViewModel() {

    private val authId: Flow<String?> = prefs.authorization.map { it?.id }.distinctUntilChanged()

    /** null = no hay recorrido en curso (no hay autorización abierta). */
    val metrics: StateFlow<TripMetrics?> = authId.flatMapLatest { auth ->
        if (auth == null) return@flatMapLatest flowOf<TripMetrics?>(null)
        combine(
            locationDao.observeSpeedStats(auth, MOVING_MIN_SPEED_MS, MAX_SPEED_ACCURACY_M),
            locationDao.observePointCount(auth),
            eventDao.observeCountByType(auth),
            prefs.driverProfile
        ) { speeds, points, events, profile ->
            TripMetrics(
                averageSpeedKmh = speeds.avgMs?.let { kmh(it) },
                maxSpeedKmh = speeds.maxMs?.let { kmh(it) },
                minSpeedKmh = speeds.minMs?.let { kmh(it) },
                points = points,
                // Custodia: el SOS es silencioso y este resumen se comparte.
                events = if (profile == "custody") events.filter { it.type != EventType.SOS.code } else events
            )
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val pending: StateFlow<PendingData?> = combine(queueDao.observeCount(), prefs.driverProfile) { c, profile ->
        // Custodia: el total es el real, pero el SOS silencioso no figura
        // como evento (sin otros eventos, "Eventos: 1" lo delataría).
        if (profile == "custody") PendingData(c.points + c.sos, c.events - c.sos, c.photos)
        else PendingData(c.points, c.events, c.photos)
    }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val tracking: StateFlow<TrackingStatus?> = combine(
        prefs.isTracking,
        locationDao.observeLastRecordAt(),
        // Los latidos sin ninguna posición no están en la tabla de posiciones.
        TrackingService.lastRecordAt
    ) { active, saved, session ->
        // Con el seguimiento activo hay un registro cada 30 s como mucho: tres
        // intervalos sin nada es que algo se cortó.
        TrackingStatus(active, listOfNotNull(saved, session).maxOrNull(), 3 * OperationalConfig.RECORD_INTERVAL_MS)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val lastSentAt: StateFlow<Long?> = prefs.lastIngestOkAt
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** (total desde la instalación, este recorrido) en bytes. */
    val dataUsage: StateFlow<Pair<Long, Long>> = prefs.dataUsage
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0L to 0L)

    val plate: StateFlow<String> = prefs.authorization.map { it?.plate.orEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "")

    /** Chequeos del teléfono, cada [REFRESH_MS] mientras la pantalla está abierta. */
    val checks: StateFlow<PhoneChecks?> = flow {
        var onlineSince: Long? = null
        while (true) {
            val now = readChecks()
            onlineSince = if (now.online) onlineSince ?: System.currentTimeMillis() else null
            emit(now.copy(onlineSince = onlineSince))
            // Una falla al leer o guardar el medidor no tiene que cerrar la pantalla.
            try {
                DataUsage.sample(prefs, prefs.authorizationSnapshot()?.id)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) { }
            delay(REFRESH_MS)
        }
    }.flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private fun readChecks(): PhoneChecks {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val status = battery?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        return PhoneChecks(
            gpsOn = lm != null && LocationManagerCompat.isLocationEnabled(lm),
            online = networkUtil.isOnline(),
            locationPermission = PermissionHandler.hasFineLocation(context),
            coarseOnly = androidx.core.content.ContextCompat.checkSelfPermission(
                context, android.Manifest.permission.ACCESS_COARSE_LOCATION
            ) == android.content.pm.PackageManager.PERMISSION_GRANTED,
            backgroundPermission = PermissionHandler.hasBackgroundLocation(context),
            batteryPct = BatteryUtil.getLevel(context),
            charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL,
            batteryUnrestricted = BatteryOptimizationUtil.isIgnoringBatteryOptimizations(context),
            notifications = NotificationManagerCompat.from(context).areNotificationsEnabled()
        )
    }

    companion object {
        /** Desde ~3 km/h se cuenta como "en movimiento" para el promedio. */
        const val MOVING_MIN_SPEED_MS = 0.83f
        /** Precisión mínima (m) de un punto para contar como velocidad máxima. */
        const val MAX_SPEED_ACCURACY_M = 30f

        private fun kmh(ms: Double): Int = Math.round(ms * 3.6).toInt()
        const val REFRESH_MS = 3_000L
    }
}
