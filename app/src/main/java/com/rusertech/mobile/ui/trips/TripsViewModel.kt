package com.rusertech.mobile.ui.trips

import android.content.Context
import android.location.LocationManager
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.location.LocationManagerCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rusertech.mobile.BuildConfig
import com.rusertech.mobile.R
import com.rusertech.mobile.data.local.prefs.UserPreferences
import com.rusertech.mobile.data.remote.api.PendingTrip
import com.rusertech.mobile.data.repository.DeviceRepository
import com.rusertech.mobile.data.repository.DeviceRepository.StartResult
import com.rusertech.mobile.data.repository.DeviceRepository.TripsResult
import com.rusertech.mobile.data.repository.EventRepository
import com.rusertech.mobile.data.repository.SosRepository
import com.rusertech.mobile.ui.common.sosFeedbackMs
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Bandeja de viajes: los asigna el servidor. El que el administrador autorizó
 * se puede iniciar; los demás se ven en gris hasta que lo autorice.
 */
@HiltViewModel
class TripsViewModel @Inject constructor(
    private val deviceRepository: DeviceRepository,
    private val sosRepository: SosRepository,
    eventRepository: EventRepository,
    private val prefs: UserPreferences,
    @ApplicationContext private val context: Context
) : ViewModel() {
    companion object {
        /** Con la pantalla abierta, cada cuánto se mira si autorizaron un viaje. */
        const val REFRESH_MS = 30_000L
    }

    /** Por qué no se pudo leer la lista. */
    enum class Problem { OFFLINE, UNAVAILABLE, NOT_RECOGNIZED }

    val driverName = prefs.driverName.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val driverPhotoAt = prefs.driverPhotoAt.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    /**
     * Hay un viaje abierto: la pantalla pasa al seguimiento. Sale de lo
     * guardado y no del botón: sirve aunque la pantalla se haya recreado (giro)
     * o el viaje se haya recuperado del servidor.
     */
    val hasOpenTrip = prefs.authorization.map { it != null }

    /** null = todavía no se pudo leer ninguna vez. */
    var trips by mutableStateOf<List<PendingTrip>?>(null); private set
    var problem by mutableStateOf<Problem?>(null); private set
    /** La ubicación del teléfono está apagada: un SOS saldría sin la posición actual. */
    var locationOff by mutableStateOf(false); private set
    /** Hora de la última lectura buena. */
    var readAt by mutableStateOf<Long?>(null); private set
    var isLoading by mutableStateOf(false); private set

    /** Id del viaje que se está iniciando. */
    var starting by mutableStateOf<String?>(null); private set
    /** Por qué no se pudo iniciar: id del viaje y mensaje. */
    var startError by mutableStateOf<Pair<String, String>?>(null); private set

    /** Un inicio falló: el servidor pudo haberlo abierto igual (respuesta perdida). */
    private var checkOpenTrip = false

    /** Hay un viaje terminado cuyo cierre todavía no llegó al servidor. */
    var pendingClose by mutableStateOf(false); private set

    /** Solo APK de prueba. */
    val canStartTest: Boolean = BuildConfig.DEBUG

    /** Vuelve a leer la bandeja; si falla, la lista anterior queda a la vista. */
    suspend fun refresh() {
        if (isLoading || starting != null) return
        isLoading = true
        val check = checkOpenTrip
        try {
            locationOff = isLocationOff()
            deviceRepository.retryPendingAuthClose()
            pendingClose = deviceRepository.hasPendingAuthClose()
            // La marca queda hasta que el servidor conteste: con mala señal
            // puede llegar la lista y no el viaje abierto.
            if (check && deviceRepository.reconcileOnStart(trips.orEmpty())) {
                checkOpenTrip = false
                val open = prefs.authorizationSnapshot()?.tripId
                if (open != null && open != startError?.first) notifyOtherOpen(open)
            }
            when (val result = deviceRepository.pendingTrips()) {
                is TripsResult.Loaded -> {
                    trips = result.trips; problem = null; readAt = System.currentTimeMillis()
                    // El error de un inicio se ve al menos hasta la lectura siguiente.
                    if (!check && !checkOpenTrip) startError = null
                }
                TripsResult.Offline -> problem = Problem.OFFLINE
                TripsResult.Unavailable -> problem = Problem.UNAVAILABLE
                // Puede ser un teléfono dado de baja: los viajes dejan de mostrarse.
                TripsResult.NotRecognized -> { trips = null; problem = Problem.NOT_RECOGNIZED }
            }
        } finally {
            isLoading = false
        }
    }

    private fun isLocationOff(): Boolean = context.getSystemService(LocationManager::class.java)
        ?.let { !LocationManagerCompat.isLocationEnabled(it) } ?: false

    private fun notifyOtherOpen(tripId: String) =
        Toast.makeText(context, context.getString(R.string.trips_other_open, tripId), Toast.LENGTH_LONG).show()

    fun refreshNow() {
        startError = null
        viewModelScope.launch { refresh() }
    }

    fun start(trip: PendingTrip) {
        if (!trip.enabled || starting != null) return
        starting = trip.id
        startError = null
        viewModelScope.launch {
            val result = deviceRepository.startTrip(trip)
            starting = null
            when (result) {
                StartResult.Started -> Unit
                is StartResult.OtherOpen -> notifyOtherOpen(result.tripId)
                is StartResult.Failed -> {
                    startError = trip.id to result.message
                    checkOpenTrip = true
                    refresh()
                }
            }
        }
    }

    fun startTest() {
        if (starting != null) return
        starting = ""
        viewModelScope.launch {
            try { deviceRepository.startLocalTest() } finally { starting = null }
        }
    }

    // ------------------------------------------------------------------
    // Botón de pánico: también entre un viaje y otro
    // ------------------------------------------------------------------

    /** SOS sin ubicación, sin enviar o ya enviado; null = ninguno (en custodia, siempre null). */
    val sosWithoutPosition = eventRepository.observeSosWithoutPosition()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    var sosResult by mutableStateOf<SosRepository.Result?>(null); private set
    private var sosFeedbackJob: Job? = null

    /** En custodia, sin vibración ni confirmación (docs/PERFILES.md). */
    fun fireSos() {
        viewModelScope.launch {
            val silent = prefs.isCustodyProfile()
            val result = sosRepository.fire(silent)
            if (result == SosRepository.Result.NO_IDENTITY || silent) return@launch
            sosFeedbackJob?.cancel()
            sosFeedbackJob = viewModelScope.launch {
                sosResult = result
                delay(sosFeedbackMs(result))
                sosResult = null
            }
        }
    }

    /** Ver [SosRepository.retryQueuedSos]. */
    fun retryQueuedSos() {
        viewModelScope.launch { sosRepository.retryQueuedSos() }
    }
}
