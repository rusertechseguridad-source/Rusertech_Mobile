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

    /** Borra lo enviado anterior a [before]; la última posición se conserva siempre. */
    @Query("DELETE FROM pending_locations WHERE isSynced = 1 AND timestamp < :before AND id != (SELECT MAX(id) FROM pending_locations)")
    suspend fun purgeSynced(before: Long)

    @Query("SELECT COUNT(*) FROM pending_locations WHERE isSynced = 0")
    fun getUnsyncedCount(): Flow<Int>

    /**
     * Borra lo ya enviado que no es del recorrido en curso ([current] = id de
     * la autorización abierta; null = no hay recorrido, se borra todo lo
     * enviado). Se conserva siempre el último punto guardado: es la última
     * posición conocida para un evento o un latido sin fix.
     */
    @Query("DELETE FROM pending_locations WHERE isSynced = 1 AND (:current IS NULL OR authorizationId IS NULL OR authorizationId != :current) AND id != (SELECT MAX(id) FROM pending_locations)")
    suspend fun purgeSyncedOutside(current: String?)

    /** Métricas: hora del último registro guardado (posición o latido). */
    @Query("SELECT MAX(timestamp) FROM pending_locations")
    fun observeLastRecordAt(): Flow<Long?>

    /** Métricas: posiciones registradas en el recorrido (sin latidos). null = todas. */
    @Query("SELECT COUNT(*) FROM pending_locations WHERE isHeartbeat = 0 AND (:auth IS NULL OR authorizationId = :auth)")
    fun observePointCount(auth: String?): Flow<Int>

    /**
     * Métricas: velocidad promedio, máxima y mínima (m/s) de los puntos en
     * movimiento del recorrido. La máxima solo con precisión buena: un salto
     * del GPS con mala precisión daría un pico irreal.
     */
    @Query(
        "SELECT AVG(speed) AS avgMs, " +
            "MAX(CASE WHEN accuracy <= :maxAccuracyM THEN speed END) AS maxMs, " +
            "MIN(speed) AS minMs " +
            "FROM pending_locations WHERE isHeartbeat = 0 AND speed >= :minSpeedMs " +
            "AND (:auth IS NULL OR authorizationId = :auth)"
    )
    fun observeSpeedStats(auth: String?, minSpeedMs: Float, maxAccuracyM: Float): Flow<SpeedStats>

    /**
     * Posición (no latido) más cercana en el tiempo a [timeMs], dentro de
     * [windowMs]: de ahí salen la velocidad y el rumbo de un evento.
     */
    @Query(
        "SELECT * FROM pending_locations WHERE isHeartbeat = 0 " +
            "AND timestamp BETWEEN :timeMs - :windowMs AND :timeMs + :windowMs " +
            "ORDER BY ABS(timestamp - :timeMs) LIMIT 1"
    )
    suspend fun getNearestFix(timeMs: Long, windowMs: Long): LocationEntity?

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

/** Velocidades del recorrido en m/s (null = sin puntos en movimiento). */
data class SpeedStats(val avgMs: Double?, val maxMs: Double?, val minMs: Double?)
