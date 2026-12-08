package com.rusertech.mobile.ui.splash

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rusertech.mobile.data.local.prefs.UserPreferences
import com.rusertech.mobile.data.remote.sync.SyncScheduler
import com.rusertech.mobile.data.repository.DeviceRepository
import com.rusertech.mobile.data.repository.EventRepository
import com.rusertech.mobile.data.repository.TripRepository
import com.rusertech.mobile.data.repository.UserRepository
import com.rusertech.mobile.ui.theme.deepSpaceGradient
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/** Destino al abrir la app. */
enum class StartDestination { LOADING, TRACKING, ACTIVATION, TRIP_CODE, CREATE_TRIP }

@HiltViewModel
class SplashViewModel @Inject constructor(
    private val userRepository: UserRepository,
    private val tripRepository: TripRepository,
    private val deviceRepository: DeviceRepository,
    private val eventRepository: EventRepository,
    private val prefs: UserPreferences,
    @com.rusertech.mobile.di.ApplicationScope private val appScope: kotlinx.coroutines.CoroutineScope,
    @ApplicationContext private val context: Context
) : ViewModel() {

    var nextDestination by mutableStateOf(StartDestination.LOADING); private set

    init {
        viewModelScope.launch {
            // P-34: la cola de eventos se empuja en este mismo proceso, sin
            // depender de que el sistema retome un trabajo de antes. REPLACE
            // (urgent): un trabajo viejo trabado no lo bloquea.
            launch {
                if (userRepository.snapshot()?.canSync == true && eventRepository.hasUnsentEvents()) {
                    SyncScheduler.enqueueSyncNow(context, urgent = true)
                }
            }
            nextDestination = route()
        }
    }

    private suspend fun route(): StartDestination {
        if (!prefs.isDeviceActivated()) {
            // 1.1.x con un viaje o seguimiento en curso: se termina con la
            // identidad vieja; después se activa el teléfono.
            val legacy = userRepository.snapshot()
            if (legacy != null) {
                withTimeoutOrNull(RECONCILE_TIMEOUT_MS) { tripRepository.refreshActiveTrip() }
                if (userRepository.isTrackingSnapshot() || prefs.activeTrip.first() != null) {
                    return StartDestination.TRACKING
                }
            }
            return StartDestination.ACTIVATION
        }
        // 1.3.0: credencial de la 1.2.0 (servidor anterior) sin código de
        // activación: no sirve para el servidor nuevo. Se borra (la cola de
        // Room se conserva) y se activa de nuevo.
        if (!prefs.hasActivationId()) {
            prefs.clearDevice()
            return StartDestination.ACTIVATION
        }
        // 1.3.0: token fresco de /auth en cada apertura, sin demorar la
        // entrada (sin red o con error se sigue con el guardado).
        appScope.launch { deviceRepository.authenticate() }
        // Con un código abierto se va directo al seguimiento (el SOS no espera
        // a la red) y la consulta al servidor sigue aparte: si el operador lo
        // cerró, la pantalla de seguimiento pasa sola al ingreso de código.
        if (prefs.authorizationSnapshot() != null) {
            appScope.launch { deviceRepository.reconcileOnStart() }
        } else {
            withTimeoutOrNull(RECONCILE_TIMEOUT_MS) { deviceRepository.reconcileOnStart() }
        }
        val auth = prefs.authorizationSnapshot() ?: return StartDestination.TRIP_CODE
        if (!auth.isFree && prefs.activeTrip.first() == null) return StartDestination.CREATE_TRIP
        return StartDestination.TRACKING
    }

    private companion object { const val RECONCILE_TIMEOUT_MS = 8_000L }
}

@Composable
fun SplashRoute(
    onDestination: (StartDestination) -> Unit,
    viewModel: SplashViewModel = hiltViewModel()
) {
    LaunchedEffect(viewModel.nextDestination) {
        if (viewModel.nextDestination != StartDestination.LOADING) onDestination(viewModel.nextDestination)
    }
    Box(Modifier.fillMaxSize().background(deepSpaceGradient()))
}
