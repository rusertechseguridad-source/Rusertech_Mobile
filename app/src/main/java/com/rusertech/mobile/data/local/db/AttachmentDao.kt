package com.rusertech.mobile.data.local.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface AttachmentDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: AttachmentEntity): Long

    /** Fotos de versiones anteriores que todavía están en un archivo, fuera de la cola. */
    @Query("SELECT * FROM pending_attachments WHERE isUploaded = 0 AND queueId IS NULL ORDER BY timestamp ASC")
    suspend fun getNotQueued(): List<AttachmentEntity>

    @Query("SELECT COUNT(*) FROM pending_attachments WHERE id = :id AND isUploaded = 0 AND queueId IS NULL")
    suspend fun countNotQueued(id: Long): Int

    @Query("UPDATE pending_attachments SET queueId = :queueId, localPath = '' WHERE id = :id")
    suspend fun setQueued(id: Long, queueId: Long)

    /** Fila sin archivo (no se puede enviar nunca): se borra. */
    @Query("DELETE FROM pending_attachments WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<Long>)

    /**
     * Borra las fotos ya entregadas (sin archivo) que no son del recorrido en
     * curso ([current] = id de la autorización abierta; null = todas). Las del
     * recorrido en curso quedan en la lista de "Fotos de carga" como subidas.
     */
    @Query("DELETE FROM pending_attachments WHERE isUploaded = 1 AND (:current IS NULL OR authorizationId IS NULL OR authorizationId != :current)")
    suspend fun purgeUploadedOutside(current: String?)

    /** Ídem por antigüedad: las subidas antes de [before]. */
    @Query("DELETE FROM pending_attachments WHERE isUploaded = 1 AND timestamp < :before")
    suspend fun purgeUploaded(before: Long)

    @Query("UPDATE pending_attachments SET isUploaded = 1, localPath = '' WHERE queueId IN (:queueIds)")
    suspend fun markUploaded(queueIds: List<Long>)

    @Query("SELECT * FROM pending_attachments ORDER BY timestamp DESC LIMIT :limit")
    fun getRecent(limit: Int = 20): Flow<List<AttachmentEntity>>

    @Query("SELECT COUNT(*) FROM pending_attachments WHERE isUploaded = 0")
    fun getPendingCount(): Flow<Int>

    /** FIX-7: rutas locales de TODAS las fotos (para borrar los archivos). */
    @Query("SELECT localPath FROM pending_attachments")
    suspend fun getAllLocalPaths(): List<String>

    /** FIX-7: purga total en logout — las fotos no llevan identidad propia. */
    @Query("DELETE FROM pending_attachments")
    suspend fun deleteAll()

    /** Filas de 1.1.x: quedan con la patente y el DNI de su login (R1). */
    @Query("UPDATE pending_attachments SET plate = COALESCE(plate, :plate), documentId = COALESCE(documentId, :documentId) WHERE plate IS NULL OR documentId IS NULL")
    suspend fun backfillLegacy(plate: String, documentId: String)
}
