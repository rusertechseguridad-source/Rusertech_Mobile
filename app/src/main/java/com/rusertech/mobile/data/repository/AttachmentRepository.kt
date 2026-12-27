package com.rusertech.mobile.data.repository

import android.content.Context
import android.net.Uri
import com.rusertech.mobile.data.local.db.AttachmentDao
import com.rusertech.mobile.data.local.db.AttachmentEntity
import com.rusertech.mobile.data.local.db.LocationDao
import com.rusertech.mobile.domain.model.AttachmentType
import com.rusertech.mobile.domain.model.UserIdentity
import com.rusertech.mobile.service.TrackingService
import com.rusertech.mobile.util.BatteryUtil
import com.rusertech.mobile.util.ImageCompressor
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Fotos de carga. Offline-first: la foto se comprime y queda en la cola de
 * envío (`events.photo`, JPEG crudo) antes de intentar la red; se borra con
 * el 200. En "Fotos de carga" queda su renglón, sin la imagen.
 *
 * Posición: sin fix de GPS se usa la última conocida; sin ninguna, la foto
 * sale sin `lat`/`lon`.
 */
@Singleton
class AttachmentRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dao: AttachmentDao,
    private val locationDao: LocationDao,
    private val prefs: com.rusertech.mobile.data.local.prefs.UserPreferences,
    private val store: RecordStore,
    private val ingestSender: IngestSender
) {
    private val storageDir: File
        get() = File(context.filesDir, "cargo_photos").apply { mkdirs() }

    // TODA la cadena (leer el original, comprimir, guardar, borrar) corre en
    // Dispatchers.IO: el llamador vive en el hilo principal y comprimir una
    // foto de 8 MP ahí congela la pantalla varios segundos.
    suspend fun saveAttachment(
        identity: UserIdentity,
        sourceUri: Uri,
        type: AttachmentType,
        notes: String,
        latitude: Double?,
        longitude: Double?,
        tripId: String?
    ): Boolean = withContext(Dispatchers.IO) {
        val temp = File(storageDir, "cargo_${System.currentTimeMillis()}.jpg")
        // Compresión SIEMPRE antes de guardar (objetivo ≤ 500 KB).
        val compressed = ImageCompressor.compressToFile(context, sourceUri, temp)
        // El original queda para reintentar o descartar desde la pantalla.
        if (!compressed) { temp.delete(); return@withContext false }

        val hasFix = latitude != null && longitude != null && !(latitude == 0.0 && longitude == 0.0)
        val lastKnown = if (hasFix) null else locationDao.getMostRecent(prefs.lastForeignPositionId())
        val lat = if (hasFix) latitude else lastKnown?.latitude
        val lon = if (hasFix) longitude else lastKnown?.longitude
        val now = System.currentTimeMillis()
        val ageSeconds = if (hasFix) TrackingService.lastFixAgeSeconds()
            else lastKnown?.fixTimeMs()?.let { now - it }?.takeIf { it >= 0 }?.div(1000)

        try {
            store.savePhoto(
                AttachmentEntity(
                    localPath = "",
                    type = type.code, notes = notes,
                    // 0,0 local = posición desconocida; no se envía.
                    latitude = lat ?: 0.0, longitude = lon ?: 0.0,
                    timestamp = now,
                    tripId = tripId ?: identity.freeTripId,
                    plate = identity.plate.ifBlank { null },
                    authorizationId = identity.authorizationId,
                    documentId = identity.documentId.ifBlank { null }
                ),
                latitude = lat, longitude = lon, fixAgeSeconds = ageSeconds,
                batteryPct = BatteryUtil.getLevel(context), jpeg = temp.readBytes()
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Memoria llena: la foto original sigue y se puede reintentar.
            android.util.Log.e("AttachmentRepository", "No se pudo guardar la foto", e)
            temp.delete()
            return@withContext false
        }
        // M2: el original de cámara (3–8 MB en cacheDir) ya cumplió su función.
        runCatching { context.contentResolver.delete(sourceUri, null, null) }
        // La foto ya está en la base; si no se puede borrar el archivo, lo
        // hace la limpieza de huérfanos.
        temp.delete()
        ingestSender.requestSend()
        true
    }

    /**
     * El conductor descartó la foto en el preview — borrar
     * el original de cámara sin dejar rastro. En IO, como todo lo de disco.
     */
    suspend fun discardCapture(sourceUri: Uri) = withContext(Dispatchers.IO) {
        runCatching { context.contentResolver.delete(sourceUri, null, null) }
        Unit
    }

    /** Llamado por AttachmentSyncWorker. */
    suspend fun syncPending(identity: UserIdentity): Result<Int> = runCatching {
        if (identity.deviceActivated) ingestSender.sendAll() else 0
    }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }

    fun getRecent(): Flow<List<AttachmentEntity>> = dao.getRecent()
    fun getPendingCount(): Flow<Int> = dao.getPendingCount()
}
