package com.rusertech.mobile.ui.tripcode

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rusertech.mobile.data.local.prefs.UserPreferences
import com.rusertech.mobile.data.repository.DeviceRepository
import com.rusertech.mobile.data.repository.DeviceRepository.RedeemResult
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Menú después de la activación: el conductor elige "Generar viaje" o
 * "Seguimiento libre" y los dos piden el código que da el operador para
 * cada viaje o seguimiento (método 14). Al terminar, hace falta uno nuevo.
 */
@HiltViewModel
class TripCodeViewModel @Inject constructor(
    private val deviceRepository: DeviceRepository,
    private val prefs: UserPreferences
) : ViewModel() {
    companion object {
        /** Alfabeto de los códigos: sin 0/O ni 1/I. */
        const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        const val LENGTH = 8
    }

    enum class Mode { TRIP, FREE }

    val driverName = prefs.driverName.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val driverPhotoAt = prefs.driverPhotoAt.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    /** null = menú; elegido = ingreso del código para ese modo. */
    var mode by mutableStateOf<Mode?>(null); private set

    var code by mutableStateOf(""); private set
    var error by mutableStateOf<String?>(null); private set
    var isLoading by mutableStateOf(false); private set

    val isValid: Boolean get() = code.length == LENGTH && code.all { it in ALPHABET }

    /**
     * El código abrió otro modo que el elegido ("Seguimiento libre" con un
     * código de viaje, o al revés): se avisa antes de seguir.
     */
    var mismatch by mutableStateOf<Next?>(null); private set

    fun continueAfterMismatch(onNext: (Next) -> Unit) {
        val next = mismatch ?: return
        mismatch = null
        onNext(next)
    }

    /** Hay un viaje terminado cuyo cierre todavía no llegó al servidor. */
    var pendingClose by mutableStateOf(false); private set

    init {
        viewModelScope.launch { pendingClose = deviceRepository.hasPendingAuthClose() }
    }

    fun choose(selected: Mode?) {
        mode = selected
        code = ""
        error = null
        mismatch = null
    }

    fun onCodeChange(input: String) {
        val clean = input.uppercase().filter { it.isLetterOrDigit() }
        // Pegado de un mensaje ("Tu código: K7M2Q9XR"): se toman los últimos 8.
        // Una tecla de más al tipear no corre el código: se ignora.
        code = when {
            clean.length <= LENGTH -> clean
            clean.length - code.length > 1 -> clean.takeLast(LENGTH)
            else -> code
        }
        error = when {
            code.any { it in "0O1I" } -> "El código no lleva 0, O, 1 ni I"
            code.any { it !in ALPHABET } -> "Solo letras y números, sin acentos ni Ñ"
            else -> null
        }
    }

    sealed interface Next {
        data object Tracking : Next
        data object CreateTrip : Next
        data object Activation : Next
    }

    /**
     * Canjea el código. Lo que abre (viaje o seguimiento libre) lo decide el
     * código que cargó el operador, no el botón elegido.
     */
    fun submit(onNext: (Next) -> Unit) {
        if (!isValid || isLoading) return
        viewModelScope.launch {
            isLoading = true
            error = null
            val result = deviceRepository.redeemTripCode(code)
            isLoading = false
            when (result) {
                is RedeemResult.Started -> {
                    pendingClose = false
                    val next = if (result.needsTripCreation) Next.CreateTrip else Next.Tracking
                    val isFree = prefs.authorizationSnapshot()?.isFree == true
                    val chosen = mode
                    if (chosen != null && isFree != (chosen == Mode.FREE)) {
                        error = if (isFree) "Este código es de seguimiento libre, no de un viaje."
                            else "Este código es de un viaje, no de seguimiento libre."
                        mismatch = next
                    } else {
                        onNext(next)
                    }
                }
                RedeemResult.Revoked -> onNext(Next.Activation)
                is RedeemResult.Failed -> {
                    error = result.message
                    pendingClose = deviceRepository.hasPendingAuthClose()
                }
            }
        }
    }
}
