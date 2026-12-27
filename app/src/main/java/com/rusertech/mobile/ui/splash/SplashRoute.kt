package com.rusertech.mobile.ui.splash

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rusertech.mobile.R
import com.rusertech.mobile.data.local.prefs.UserPreferences
import com.rusertech.mobile.data.remote.sync.SyncScheduler
import com.rusertech.mobile.data.repository.DeviceRepository
import com.rusertech.mobile.data.repository.EventRepository
import com.rusertech.mobile.data.repository.TripRepository
import com.rusertech.mobile.data.repository.UserRepository
import com.rusertech.mobile.ui.common.contactOperator
import com.rusertech.mobile.ui.theme.TechGlowCyan
import com.rusertech.mobile.ui.theme.TextPrimary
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

    /** La base no se pudo abrir (casi siempre, memoria del teléfono llena). */
    var storageError by mutableStateOf(false); private set

    private suspend fun openRoute() {
        nextDestination = try {
            route()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.e("Splash", "No se pudo abrir la base del teléfono", e)
            storageError = true
            return
        }
    }

    var retrying by mutableStateOf(false); private set

    fun retry() {
        if (retrying) return
        retrying = true
        viewModelScope.launch {
            storageError = false
            openRoute()
            retrying = false
        }
    }

    init {
        viewModelScope.launch {
            // P-34: la cola de eventos se empuja en este mismo proceso, sin
            // depender de que el sistema retome un trabajo de antes. REPLACE
            // (urgent): un trabajo viejo trabado no lo bloquea.
            launch {
                try {
                    if (userRepository.snapshot()?.canSync == true && eventRepository.hasUnsentEvents()) {
                        SyncScheduler.enqueueSyncNow(context, urgent = true)
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // La pantalla lo avisa ([storageError]).
                    android.util.Log.e("Splash", "No se pudo leer la cola", e)
                }
            }
            openRoute()
        }
    }

    private suspend fun route(): StartDestination {
        if (!prefs.isDeviceActivated()) {
            // También con un viaje de 1.1.x en curso: el servidor anterior ya
            // no se usa y sin activar no saldría nada, tampoco un SOS. Lo
            // guardado se conserva y sube después.
            return StartDestination.ACTIVATION
        }
        // 1.3.0: credencial de la 1.2.0 (servidor anterior) sin código de
        // activación: no sirve para el servidor nuevo. Se borra (la cola de
        // Room se conserva) y se activa de nuevo.
        if (!prefs.hasActivationId()) {
            prefs.clearDevice()
            return StartDestination.ACTIVATION
        }
        // Activado sin assetID: no sale ningún registro. La activación lo
        // explica y permite cargar otro código.
        if (!prefs.hasAssetId()) return StartDestination.ACTIVATION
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
    Box(Modifier.fillMaxSize().background(deepSpaceGradient()), contentAlignment = Alignment.Center) {
        if (viewModel.retrying) CircularProgressIndicator(color = TechGlowCyan)
        else if (viewModel.storageError) {
            val context = LocalContext.current
            val phone = stringResource(R.string.operator_contact_phone)
            val help = stringResource(R.string.splash_storage_whatsapp)
            Column(Modifier.padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.splash_storage_error), fontSize = 17.sp, color = TextPrimary, textAlign = TextAlign.Center)
                Spacer(Modifier.height(20.dp))
                Button(onClick = { viewModel.retry() }, modifier = Modifier.fillMaxWidth().height(56.dp)) {
                    Text(stringResource(R.string.splash_retry), fontSize = 16.sp)
                }
                if (phone.isNotBlank()) {
                    Spacer(Modifier.height(12.dp))
                    TextButton(onClick = { contactOperator(context, phone, help) }, modifier = Modifier.fillMaxWidth().height(56.dp)) {
                        Text(stringResource(R.string.splash_contact_operator), fontSize = 16.sp, color = TechGlowCyan)
                    }
                }
            }
        }
    }
}
