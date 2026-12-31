package com.rusertech.mobile.data.local.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface EventDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entity: EventEntity): Long

    @Query("SELECT * FROM tracking_events WHERE isSynced = 0 ORDER BY timestamp ASC LIMIT :limit")
    suspend fun getUnsynced(limit: Int = 30): List<EventEntity>

    @Query("UPDATE tracking_events SET isSynced = 1 WHERE queueId IN (:queueIds)")
    suspend fun markSynced(queueIds: List<Long>)

    @Query("SELECT COUNT(*) FROM tracking_events WHERE awaitingFix = 1 AND isSynced = 0")
    suspend fun countAwaitingFix(): Int

    /**
     * SOS creados sin ninguna posición y sin una posterior que diga dónde está
     * el conductor: 0 = alguno falta enviar, 1 = ya salieron, null = ninguno.
     */
    @Query(SOS_WITHOUT_POSITION)
    suspend fun sosWithoutPosition(): Int?

    /** Ídem, observable: estado del botón y pantalla encendida (P-17, P-26). */
    @Query(SOS_WITHOUT_POSITION)
    fun observeSosWithoutPosition(): Flow<Int?>

    /** Eventos sin enviar creados sin ninguna posición. */
    @Query("SELECT * FROM tracking_events WHERE awaitingFix = 1 AND isSynced = 0")
    suspend fun getAwaitingFix(): List<EventEntity>

    /** Les pone la posición del primer fix real (mapa e historial). */
    @Query("UPDATE tracking_events SET latitude = :lat, longitude = :lng, awaitingFix = 0 WHERE id IN (:ids)")
    suspend fun resolveAwaitingFix(ids: List<Long>, lat: Double, lng: Double): Int

    @Query("SELECT * FROM tracking_events ORDER BY timestamp DESC LIMIT :limit")
    fun getRecent(limit: Int = 30): Flow<List<EventEntity>>

    /** SOS sin enviar desde [sinceMillis] (pospone el borrado del registro). */
    @Query("SELECT COUNT(*) FROM tracking_events WHERE isSynced = 0 AND type = 'MOB_SOS' AND timestamp >= :sinceMillis")
    suspend fun countUnsentSosSince(sinceMillis: Long): Int

    @Query("SELECT COUNT(*) FROM tracking_events WHERE isSynced = 0")
    fun getUnsyncedCount(): Flow<Int>

    /** SOS sin enviar: en custodia no se cuentan a la vista como eventos. */
    @Query("SELECT COUNT(*) FROM tracking_events WHERE isSynced = 0 AND type = 'MOB_SOS'")
    fun observeUnsentSosCount(): Flow<Int>

    /**
     * P-34: hora de creación del evento más viejo que sigue sin salir; null si
     * no hay ninguno.
     */
    @Query("SELECT MIN(timestamp) FROM tracking_events WHERE isSynced = 0")
    fun observeOldestUnsentTimestamp(): Flow<Long?>

    /** Ídem sin los SOS: en custodia son silenciosos y no disparan avisos. */
    @Query("SELECT MIN(timestamp) FROM tracking_events WHERE isSynced = 0 AND type != 'MOB_SOS'")
    fun observeOldestUnsentVisible(): Flow<Long?>

    /** Ídem, lectura única. */
    @Query("SELECT MIN(timestamp) FROM tracking_events WHERE isSynced = 0")
    suspend fun getOldestUnsentTimestamp(): Long?

    @Query("DELETE FROM tracking_events WHERE isSynced = 1 AND timestamp < :before")
    suspend fun purgeSynced(before: Long)

    /**
     * Borra lo enviado que no es del recorrido en curso ([current]; null = todo
     * lo enviado). Un SOS que salió sin ubicación queda hasta mandar una
     * posición, como mucho 24 h. Va antes que la purga de posiciones: mira
     * si hubo una.
     */
    @Query(
        "DELETE FROM tracking_events WHERE id IN (SELECT e.id FROM tracking_events e WHERE e.isSynced = 1 " +
            "AND (:current IS NULL OR e.authorizationId IS NULL OR e.authorizationId != :current) " +
            "AND (e.awaitingFix = 0 OR e.type != 'MOB_SOS' OR " + LOCATED_AFTER + "))"
    )
    suspend fun purgeSyncedOutside(current: String?)

    /** Métricas: eventos del recorrido por tipo. null = todos. */
    @Query("SELECT type, COUNT(*) AS count FROM tracking_events WHERE (:auth IS NULL OR authorizationId = :auth) GROUP BY type ORDER BY count DESC")
    fun observeCountByType(auth: String?): Flow<List<TypeCount>>

    /** FIX-7: purga total en logout — los eventos no llevan identidad propia. */
    @Query("DELETE FROM tracking_events")
    suspend fun deleteAll()

    /** B3: eventos con posición real para marcar sobre el rastro del mapa. */
    @Query("SELECT * FROM tracking_events WHERE timestamp >= :since AND awaitingFix = 0 ORDER BY timestamp ASC")
    suspend fun getEventsSince(since: Long): List<EventEntity>

    /** Filas de 1.1.x: quedan con la patente y el DNI de su login (R1). */
    @Query("UPDATE tracking_events SET plate = COALESCE(plate, :plate), documentId = COALESCE(documentId, :documentId) WHERE plate IS NULL OR documentId IS NULL")
    suspend fun backfillLegacy(plate: String, documentId: String)
}

/**
 * Hay una posición real para el servidor posterior al evento `e` (los puntos
 * que quedan solo en el teléfono no cuentan); si el evento ya salió, una
 * que también salió. Un minuto de margen: la hora del GPS y la del teléfono
 * difieren.
 */
private const val LOCATED_AFTER =
    "EXISTS (SELECT 1 FROM pending_locations l WHERE l.isHeartbeat = 0 AND l.queueId IS NOT NULL " +
        "AND l.timestamp >= e.timestamp - 60000 AND (e.isSynced = 0 OR l.isSynced = 1))"

private const val SOS_WITHOUT_POSITION =
    "SELECT MIN(isSynced) FROM tracking_events e WHERE e.awaitingFix = 1 AND e.type = 'MOB_SOS' AND NOT " + LOCATED_AFTER

/** Cantidad de eventos de un tipo (métricas). */
data class TypeCount(val type: String, val count: Int)
