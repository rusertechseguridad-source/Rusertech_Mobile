package com.rusertech.mobile.data.local.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface LocationDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: LocationEntity): Long

    @Query("SELECT * FROM pending_locations WHERE isSynced = 0 ORDER BY timestamp ASC LIMIT :limit")
    suspend fun getUnsynced(limit: Int = 50): List<LocationEntity>

    /** Como [getUnsynced], salteando los que el servidor rechazó en este ciclo. */
    @Query("SELECT * FROM pending_locations WHERE isSynced = 0 AND id NOT IN (:skip) ORDER BY timestamp ASC LIMIT :limit")
    suspend fun getUnsyncedExcept(skip: List<Long>, limit: Int = 50): List<LocationEntity>

    @Query("UPDATE pending_locations SET isSynced = 1 WHERE id IN (:ids)")
    suspend fun markSynced(ids: List<Long>)

    @Query("DELETE FROM pending_locations WHERE isSynced = 1 AND timestamp < :before")
    suspend fun purgeSynced(before: Long)

    @Query("SELECT COUNT(*) FROM pending_locations WHERE isSynced = 0")
    fun getUnsyncedCount(): Flow<Int>

    /**
     * Última posición conocida (para eventos emitidos sin fix de GPS). Por
     * orden de guardado (id autoincremental), no por timestamp: los puntos
     * llevan la hora GPS y los heartbeats la del teléfono, y mezclarlas puede
     * elegir una fila que no es la última (P-10).
     */
    @Query("SELECT * FROM pending_locations ORDER BY id DESC LIMIT 1")
    suspend fun getMostRecent(): LocationEntity?

    /** FIX-7: purga total en logout — los puntos no llevan identidad propia. */
    @Query("DELETE FROM pending_locations")
    suspend fun deleteAll()

    /** B3: rastro del recorrido para el mapa (sincronizados o no — viven 24 h). */
    @Query("SELECT * FROM pending_locations WHERE timestamp >= :since ORDER BY timestamp ASC")
    suspend fun getTrackSince(since: Long): List<LocationEntity>

    /** Filas de 1.1.x: quedan con la patente y el DNI de su login (R1). */
    @Query("UPDATE pending_locations SET plate = COALESCE(plate, :plate), documentId = COALESCE(documentId, :documentId) WHERE plate IS NULL OR documentId IS NULL")
    suspend fun backfillLegacy(plate: String, documentId: String)
}
