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

/** Ingreso del código de viaje o de seguimiento libre (método 14). */
@HiltViewModel
class TripCodeViewModel @Inject constructor(
    private val deviceRepository: DeviceRepository,
    prefs: UserPreferences
) : ViewModel() {
    companion object {
        /** Alfabeto de los códigos: sin 0/O ni 1/I. */
        const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        const val LENGTH = 8
    }

    val driverName = prefs.driverName.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    var code by mutableStateOf(""); private set
    var error by mutableStateOf<String?>(null); private set
    var isLoading by mutableStateOf(false); private set

    val isValid: Boolean get() = code.length == LENGTH && code.all { it in ALPHABET }

    /** Hay un viaje terminado cuyo cierre todavía no llegó al servidor. */
    var pendingClose by mutableStateOf(false); private set

    init {
        viewModelScope.launch { pendingClose = deviceRepository.hasPendingAuthClose() }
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
                    onNext(if (result.needsTripCreation) Next.CreateTrip else Next.Tracking)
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
