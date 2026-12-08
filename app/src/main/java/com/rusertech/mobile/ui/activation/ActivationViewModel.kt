package com.rusertech.mobile.ui.activation

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rusertech.mobile.data.repository.DeviceRepository
import com.rusertech.mobile.data.repository.DeviceRepository.ActivationCheck
import com.rusertech.mobile.util.CuitValidator
import com.rusertech.mobile.util.IdentityValidator
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject

/**
 * Activación del teléfono (métodos 12 y 13): formulario y espera de la
 * aprobación del operador. La pantalla consulta solo mientras está visible.
 */
@HiltViewModel
class ActivationViewModel @Inject constructor(
    private val deviceRepository: DeviceRepository
) : ViewModel() {
    var documentId by mutableStateOf(""); private set
    var name by mutableStateOf(""); private set
    var cuit by mutableStateOf(""); private set
    var documentError by mutableStateOf<String?>(null); private set
    var nameError by mutableStateOf<String?>(null); private set
    var cuitError by mutableStateOf<String?>(null); private set
    var message by mutableStateOf<String?>(null); private set
    var isLoading by mutableStateOf(false); private set

    /** null = todavía no se sabe; true = hay solicitud enviada y se espera. */
    var waiting by mutableStateOf<Boolean?>(null); private set
    var lastCheckAt by mutableLongStateOf(0L); private set
    var offline by mutableStateOf(false); private set
    var approved by mutableStateOf(false); private set
    /** Segundos que pidió la API antes de volver a consultar (429). */
    var retryAfterSeconds by mutableStateOf<Long?>(null); private set

    private val checkLock = Mutex()

    init {
        viewModelScope.launch {
            waiting = deviceRepository.hasPendingActivation()
        }
    }

    val isValid: Boolean
        get() = IdentityValidator.isValid(documentId) && name.trim().length >= 3 && CuitValidator.isValid(cuit)

    fun onDocumentChange(input: String) {
        documentId = input.take(20)
        documentError = if (documentId.isNotEmpty()) IdentityValidator.errorOrNull(documentId) else null
        message = null
    }

    fun onNameChange(input: String) {
        name = input.take(80)
        nameError = null
        message = null
    }

    fun onCuitChange(input: String) {
        cuit = input.filter { it.isDigit() || it == '-' }.take(13)
        cuitError = if (CuitValidator.normalize(cuit).length == 11) CuitValidator.errorOrNull(cuit) else null
        message = null
    }

    fun submit() {
        documentError = IdentityValidator.errorOrNull(documentId)
        nameError = if (name.trim().length < 3) "Escribí tu nombre y apellido" else null
        cuitError = CuitValidator.errorOrNull(cuit)
        if (documentError != null || nameError != null || cuitError != null || isLoading) return
        viewModelScope.launch {
            isLoading = true
            message = null
            val result = deviceRepository.requestActivation(
                IdentityValidator.normalize(documentId), name.trim(), CuitValidator.normalize(cuit)
            )
            isLoading = false
            if (result.isSuccess) {
                waiting = true
                lastCheckAt = System.currentTimeMillis()
            } else {
                message = result.exceptionOrNull()?.message ?: "No se pudo enviar"
            }
        }
    }

    /** Una consulta a la vez (método 13). Devuelve los segundos hasta la próxima. */
    suspend fun checkOnce(): Long = checkLock.withLock {
        if (waiting != true || approved) return@withLock 10L
        when (val r = deviceRepository.checkActivation()) {
            is ActivationCheck.Pending -> { offline = false; retryAfterSeconds = r.checkAfterSeconds }
            ActivationCheck.Approved -> { offline = false; approved = true }
            is ActivationCheck.NeedsNewRequest -> {
                offline = false
                waiting = false
                message = r.message.ifBlank { null }
            }
            is ActivationCheck.Offline -> { offline = true; retryAfterSeconds = r.retryAfterSeconds }
        }
        lastCheckAt = System.currentTimeMillis()
        (retryAfterSeconds ?: 10L).coerceIn(5L, 300L)
    }
}
