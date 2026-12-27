package com.rusertech.mobile.ui.attachments

import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rusertech.mobile.data.local.db.AttachmentEntity
import com.rusertech.mobile.data.repository.AttachmentRepository
import com.rusertech.mobile.data.repository.UserRepository
import com.rusertech.mobile.domain.model.AttachmentType
import com.rusertech.mobile.service.TrackingService
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class AttachmentsViewModel @Inject constructor(
    private val attachmentRepository: AttachmentRepository,
    private val userRepository: UserRepository,
    private val prefs: com.rusertech.mobile.data.local.prefs.UserPreferences,
    private val savedState: SavedStateHandle
) : ViewModel() {
    // Categoría, nota y foto sobreviven a que el sistema cierre la app con la
    // cámara abierta: si no, la foto saldría con otra categoría.
    var selectedType by mutableStateOf(
        AttachmentType.entries.firstOrNull { it.name == savedState.get<String>(KEY_TYPE) } ?: AttachmentType.CARGO_START
    ); private set
    var notes by mutableStateOf(savedState.get<String>(KEY_NOTES) ?: ""); private set
    var lastSaveOk by mutableStateOf<Boolean?>(null); private set

    // La foto tomada queda en PREVIEW hasta que el
    // conductor confirme "Enviar" — nada se encola sin confirmación.
    var pendingPhotoUri by mutableStateOf(savedState.get<Uri>(KEY_PHOTO)); private set

    private fun setPhoto(uri: Uri?) {
        pendingPhotoUri = uri
        savedState[KEY_PHOTO] = uri
    }

    // Compresión en curso — la UI muestra progreso y
    // deshabilita los botones mientras tanto.
    var isSaving by mutableStateOf(false); private set

    val recent: StateFlow<List<AttachmentEntity>> = attachmentRepository.getRecent()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val pendingCount: StateFlow<Int> = attachmentRepository.getPendingCount()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    fun onTypeSelected(type: AttachmentType) {
        // Cambiar de categoría limpia la nota. Sin esto,
        // una foto de incidente podía salir con la nota de la entrega anterior.
        if (type != selectedType) {
            selectedType = type
            savedState[KEY_TYPE] = type.name
            onNotesChange("")
        }
    }

    fun onNotesChange(value: String) {
        notes = value.take(200)
        savedState[KEY_NOTES] = notes
    }

    /** Se abre la cámara, que va a escribir la foto en [uri]. */
    fun onCameraOpened(uri: Uri) { savedState[KEY_CAPTURE] = uri }

    /** La cámara terminó: la foto queda en vista previa. */
    fun onCameraResult(success: Boolean) {
        val uri = savedState.remove<Uri>(KEY_CAPTURE)
        if (success && uri != null) onPhotoCaptured(uri)
    }

    /** La cámara devolvió una foto: mostrarla en preview, sin subir nada. */
    private fun onPhotoCaptured(uri: Uri) {
        setPhoto(uri)
        lastSaveOk = null
    }

    /** Item 6: confirmación explícita — recién acá se comprime y encola. */
    fun sendPendingPhoto() {
        val uri = pendingPhotoUri ?: return
        if (isSaving) return
        viewModelScope.launch {
            val identity = userRepository.snapshot() ?: return@launch
            isSaving = true
            // Posición null-safe (misma política que los eventos: nada de 0,0)
            // y vínculo con el viaje activo si lo hay (FIX-9).
            val location = TrackingService.lastLocation.value
            val activeTrip = prefs.activeTrip.first()
            // saveAttachment corre TODO el trabajo de disco en Dispatchers.IO
            // (item 3): este launch vive en Main y no se congela.
            val ok = attachmentRepository.saveAttachment(
                identity = identity, sourceUri = uri, type = selectedType, notes = notes,
                latitude = location?.latitude, longitude = location?.longitude,
                tripId = activeTrip?.tripId
            )
            isSaving = false
            lastSaveOk = ok
            // Si no se guardó, la foto y la nota quedan para reintentar.
            if (ok) {
                setPhoto(null)
                onNotesChange("")
            }
        }
    }

    /** Item 6: descartar la toma — borra el original y permite repetir. */
    fun discardPendingPhoto() {
        val uri = pendingPhotoUri ?: return
        if (isSaving) return
        setPhoto(null)
        viewModelScope.launch { attachmentRepository.discardCapture(uri) }
    }

    private companion object {
        const val KEY_PHOTO = "pending_photo"
        const val KEY_CAPTURE = "capture"
        const val KEY_TYPE = "type"
        const val KEY_NOTES = "notes"
    }
}
