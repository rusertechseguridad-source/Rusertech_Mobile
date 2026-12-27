package com.rusertech.mobile.ui.activation

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rusertech.mobile.data.repository.DeviceRepository
import com.rusertech.mobile.data.repository.DeviceRepository.ActivateResult
import com.rusertech.mobile.data.repository.DeviceRepository.AuthOutcome
import com.rusertech.mobile.util.ActivationCode
import com.rusertech.mobile.util.SelfieProcessor
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * 1.3.0: registro del teléfono con el código de activación y una selfie
 * (`POST /activate`), y el primer token (`POST /auth`).
 */
@HiltViewModel
class ActivationViewModel @Inject constructor(
    private val deviceRepository: DeviceRepository,
    private val savedState: SavedStateHandle,
    @ApplicationContext private val context: Context
) : ViewModel() {

    /** Formulario, guía de la selfie y vista previa de la foto. */
    enum class Stage { FORM, GUIDE, PREVIEW }

    var stage by mutableStateOf(Stage.FORM); private set

    // El código sobrevive a que el sistema cierre la app con la cámara abierta.
    var code by mutableStateOf(savedState.get<String>(KEY_CODE) ?: ""); private set
    var codeError by mutableStateOf<String?>(null); private set

    /** Selfie aceptada por el conductor (miniatura y JPEG a enviar). */
    var selfieThumb by mutableStateOf<Bitmap?>(null); private set
    private var selfieJpeg: ByteArray? = null

    /** Foto recién sacada, a aceptar o repetir. */
    var preview by mutableStateOf<Bitmap?>(null); private set
    private var previewJpeg: ByteArray? = null
    var processingPhoto by mutableStateOf(false); private set

    var isLoading by mutableStateOf(false); private set
    var message by mutableStateOf<String?>(null); private set

    /** Activado sin `assetID`: el mensaje al operador pide un código nuevo. */
    var missingAsset by mutableStateOf(false); private set

    private suspend fun missingAssetMessage(): String? =
        deviceRepository.missingAssetMessage().also { missingAsset = it != null }

    /** null = se está viendo; true = registrado, falta el token de /auth. */
    var registered by mutableStateOf<Boolean?>(null); private set

    init {
        viewModelScope.launch {
            registered = deviceRepository.needsAuthRetry()
            if (deviceRepository.consumeRevokedNotice()) {
                message = "Tu operador desactivó este teléfono o le cambió el código. Pedile un código nuevo para seguir."
            } else if (registered == false) {
                message = missingAssetMessage()
            }
        }
    }

    val canActivate: Boolean
        get() = ActivationCode.isValid(code) && selfieJpeg != null && !isLoading && !processingPhoto

    fun onCodeChange(input: String) {
        code = ActivationCode.extract(input)
        savedState[KEY_CODE] = code
        codeError = ActivationCode.errorOrNull(code)
        message = null
    }

    fun openGuide() {
        message = null
        cameraDenied = false
        stage = Stage.GUIDE
    }

    fun backToForm() {
        stage = Stage.FORM
    }

    /** Permiso de cámara negado: la pantalla ofrece abrir los ajustes de la app. */
    var cameraDenied by mutableStateOf(false); private set

    fun onCameraError(text: String, permissionDenied: Boolean = false) {
        message = text
        cameraDenied = permissionDenied
        stage = Stage.FORM
    }

    fun onPasteEmpty() {
        message = "No hay nada copiado. Copiá el código del mensaje del operador."
    }

    /** Desde "Teléfono registrado": descarta ese código y vuelve al formulario. */
    fun useAnotherCode() {
        viewModelScope.launch {
            deviceRepository.forgetActivation()
            message = null
            registered = false
            stage = Stage.FORM
        }
    }

    /** La cámara escribió la foto en [uri] (archivo temporal, se borra acá). */
    fun onPhotoTaken(uri: Uri) {
        viewModelScope.launch {
            processingPhoto = true
            val selfie = withContext(Dispatchers.IO) {
                SelfieProcessor.process(context, uri).also {
                    runCatching { context.contentResolver.delete(uri, null, null) }
                }
            }
            processingPhoto = false
            if (selfie == null) {
                message = "No se pudo leer la foto. Sacala de nuevo."
                stage = Stage.GUIDE
            } else {
                preview = selfie.bitmap
                previewJpeg = selfie.jpeg
                previewFaceFound = selfie.faceFound
                stage = Stage.PREVIEW
            }
        }
    }

    /** false: no se encontró la cara y la foto quedó entera. */
    var previewFaceFound by mutableStateOf(true); private set

    fun acceptPhoto() {
        selfieThumb = preview
        selfieJpeg = previewJpeg
        preview = null
        previewJpeg = null
        stage = Stage.FORM
    }

    fun retakePhoto() {
        preview = null
        previewJpeg = null
        stage = Stage.GUIDE
    }

    fun activate(onDone: () -> Unit) {
        val jpeg = selfieJpeg
        if (!ActivationCode.isValid(code)) { codeError = "Pegá el código completo que te dio el operador"; return }
        if (jpeg == null) { message = "Falta la selfie"; return }
        if (isLoading) return
        viewModelScope.launch {
            isLoading = true
            message = null
            when (val r = deviceRepository.activate(code, jpeg)) {
                ActivateResult.Done -> onDone()
                is ActivateResult.Registered -> { registered = true; message = r.message }
                is ActivateResult.Failed -> message = r.message
                // Código rechazado: se vacía el campo para cargar otro; la
                // selfie se conserva.
                is ActivateResult.Rejected -> {
                    code = ""
                    savedState[KEY_CODE] = ""
                    codeError = null
                    missingAssetMessage()
                    message = r.message
                }
            }
            isLoading = false
        }
    }

    /** Registrado sin token: vuelve a pedir el token a /auth. */
    fun retryAuth(onDone: () -> Unit) {
        if (isLoading) return
        viewModelScope.launch {
            isLoading = true
            message = null
            when (deviceRepository.authenticate()) {
                AuthOutcome.OK -> {
                    val missing = missingAssetMessage()
                    if (missing == null) onDone() else { registered = false; message = missing }
                }
                AuthOutcome.OFFLINE -> message = "Sin conexión, probá de nuevo"
                // El 401 ya borró el código: hay que cargar uno nuevo.
                AuthOutcome.UNAUTHORIZED -> {
                    registered = false
                    code = ""
                    savedState[KEY_CODE] = ""
                    message = "El servidor no aceptó el código. Pedile uno nuevo al operador."
                }
                AuthOutcome.NO_CODE -> { registered = false; message = "Volvé a cargar el código de activación." }
            }
            isLoading = false
        }
    }

    private companion object { const val KEY_CODE = "activation_code" }
}
