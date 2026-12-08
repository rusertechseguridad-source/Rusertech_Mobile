package com.rusertech.mobile.ui.splash

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import android.content.Context
import com.rusertech.mobile.data.remote.sync.SyncScheduler
import com.rusertech.mobile.data.repository.EventRepository
import com.rusertech.mobile.data.repository.TripRepository
import com.rusertech.mobile.data.repository.UserRepository
import com.rusertech.mobile.ui.theme.deepSpaceGradient
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SplashViewModel @Inject constructor(
    private val userRepository: UserRepository,
    private val tripRepository: TripRepository,
    private val eventRepository: EventRepository,
    @ApplicationContext private val context: Context
) : ViewModel() {
    
    // 0 = Loading, 1 = Tracking (Active Trip or Free), 2 = ModeSelection, 3 = Registration
    var nextDestination by mutableStateOf(0); private set

    init {
        viewModelScope.launch {
            val identity = userRepository.snapshot()
            if (identity == null) {
                nextDestination = 3
            } else {
                // P-34: al abrir la app, la cola de eventos se empuja en este
                // mismo proceso, sin depender de que el sistema retome un
                // trabajo que quedó de antes (con la app cerrada por el
                // fabricante, ese trabajo puede no correr, o haber sido
                // borrado). Va antes de la consulta del viaje, que puede
                // tardar. REPLACE (urgent): un trabajo viejo trabado no lo
                // bloquea.
                launch {
                    if (eventRepository.hasUnsentEvents()) {
                        SyncScheduler.enqueueSyncNow(context, urgent = true)
                    }
                }
                tripRepository.refreshActiveTrip() // sync
                val isTracking = userRepository.isTrackingSnapshot()
                if (isTracking) {
                    nextDestination = 1
                } else {
                    nextDestination = 2
                }
            }
        }
    }
}

@Composable
fun SplashRoute(
    // Se eliminó el parámetro `onRegistered`, que nunca se
    // usó. Verificado antes de borrar (a diferencia del logout: parámetro
    // sin uso = posible funcionalidad desconectada): acá NO había
    // funcionalidad perdida — el ruteo del Splash cubre los tres destinos con
    // los callbacks restantes, y el registro navega por SU propio
    // `onRegistered` en RegistrationScreen, que sí está cableado.
    onNavigateToTracking: () -> Unit,
    onNavigateToModeSelection: () -> Unit,
    onNeedsRegistration: () -> Unit,
    viewModel: SplashViewModel = hiltViewModel()
) {
    LaunchedEffect(viewModel.nextDestination) {
        when (viewModel.nextDestination) {
            1 -> onNavigateToTracking()
            2 -> onNavigateToModeSelection()
            3 -> onNeedsRegistration()
        }
    }
    Box(Modifier.fillMaxSize().background(deepSpaceGradient()))
}
