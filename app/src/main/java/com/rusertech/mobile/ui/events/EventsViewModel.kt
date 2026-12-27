package com.rusertech.mobile.ui.events

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rusertech.mobile.data.local.db.EventEntity
import com.rusertech.mobile.data.local.prefs.UserPreferences
import com.rusertech.mobile.data.repository.EventRepository
import com.rusertech.mobile.data.repository.SosRepository
import com.rusertech.mobile.data.repository.UserRepository
import com.rusertech.mobile.domain.model.EventType
import com.rusertech.mobile.domain.model.UserIdentity
import com.rusertech.mobile.service.TrackingService
import com.rusertech.mobile.ui.common.sosFeedbackMs
import com.rusertech.mobile.util.NetworkUtil
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class EventsViewModel @Inject constructor(
    private val eventRepository: EventRepository,
    private val userRepository: UserRepository,
    private val userPreferences: UserPreferences,
    private val networkUtil: NetworkUtil,
    private val sosRepository: SosRepository
) : ViewModel() {
    val userIdentity: StateFlow<UserIdentity?> = userRepository.userIdentity
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val isOnline: StateFlow<Boolean> = networkUtil.isOnlineFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    private val _feedback = MutableStateFlow<String?>(null)
    val feedback: StateFlow<String?> = _feedback.asStateFlow()
    // Custodia: el SOS es silencioso, no queda a la vista en el historial.
    val recentEvents: StateFlow<List<EventEntity>> = eventRepository.getRecent()
        .combine(userPreferences.driverProfile) { events, profile ->
            if (profile == "custody") events.filter { it.type != EventType.SOS.code } else events
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val pendingCount: StateFlow<Int> = combine(
        eventRepository.getUnsyncedCount(), eventRepository.observeUnsentSosCount(), userPreferences.driverProfile
    ) { all, sos, profile -> if (profile == "custody") all - sos else all }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    fun fireEvent(type: EventType, metadata: Map<String, String> = emptyMap()) {
        viewModelScope.launch {
            val identity = userRepository.userIdentity.firstOrNull() ?: return@launch
            // Sin fix de GPS se pasa null — NUNCA 0,0. EventRepository resuelve:
            // última posición conocida (staleLocation) o encolar hasta el primer fix.
            // B6: el detalle (categoría de incidente, tipo de checkpoint) va en
            // metadata — el diccionario MOB_ no crece.
            // A1: fix reciente o null (el evento sale como posición vieja).
            val location = TrackingService.freshLocation()
            eventRepository.createEvent(type, identity, location?.latitude, location?.longitude,
                metadata = metadata, tripId = currentTripId())
            _feedback.value = type.displayName; delay(3000); _feedback.value = null
        }
    }

    /**
     * Viaje activo en el momento de crear el evento (null en Tracking Libre).
     * Se lee de DataStore en cada disparo, sin cachear: el viaje puede
     * crearse o cerrarse mientras esta pantalla sigue viva.
     */
    private suspend fun currentTripId(): String? =
        userPreferences.activeTrip.firstOrNull()?.tripId

    // Confirmación del último SOS; la pantalla arma el texto con strings.xml.
    private val _sosResult = MutableStateFlow<SosRepository.Result?>(null)
    val sosResult: StateFlow<SosRepository.Result?> = _sosResult.asStateFlow()
    private var sosFeedbackJob: Job? = null

    fun fireSOS() {
        viewModelScope.launch {
            // Custodia: SOS silencioso, sin vibración ni confirmación (docs/PERFILES.md).
            val silent = userPreferences.isCustodyProfile()
            val result = sosRepository.fire(silent)
            if (result == SosRepository.Result.NO_IDENTITY || silent) return@launch
            sosFeedbackJob?.cancel()
            sosFeedbackJob = viewModelScope.launch {
                _sosResult.value = result
                delay(sosFeedbackMs(result))
                _sosResult.value = null
            }
        }
    }
}
