package com.rusertech.mobile.data.local.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RawQuery
import androidx.sqlite.db.SupportSQLiteQuery
import kotlinx.coroutines.flow.Flow

/** Fila de la cola sin la foto: las listas nunca cargan imágenes en memoria. */
data class QueueRow(
    val id: Long,
    val epoch: Long,
    val eventID: Int,
    val posAge: Int?,
    val lat: Double?,
    val lon: Double?,
    val speed: Int?,
    val course: Int?,
    val bat: Int?,
    val message: String?
)

/** Lo que falta enviar, por clase (métricas). */
data class QueueCount(val points: Int, val events: Int, val sos: Int, val photos: Int)

/**
 * Cola de envío. Los números fijos de las consultas son los eventID de
 * `IngestMapper`: 0 posición, 1 SOS, 11 latido, 16 a 19 fotos.
 */
@Dao
interface QueueDao {
    @Insert
    suspend fun insert(row: QueueEntity): Long

    /** Con posición, sin contar SOS ni fotos, por hora. */
    @Query("SELECT id, epoch, eventID, posAge, lat, lon, speed, course, bat, message FROM events WHERE eventID != 1 AND eventID NOT BETWEEN 16 AND 19 AND lat IS NOT NULL AND id NOT IN (:skip) ORDER BY epoch, id LIMIT :limit")
    suspend fun nextLight(skip: List<Long>, limit: Int): List<QueueRow>

    /** El más nuevo de [nextLight]. */
    @Query("SELECT id, epoch, eventID, posAge, lat, lon, speed, course, bat, message FROM events WHERE eventID != 1 AND eventID NOT BETWEEN 16 AND 19 AND lat IS NOT NULL ORDER BY id DESC LIMIT 1")
    suspend fun newestLight(): QueueRow?

    /** Registros sin ninguna posición conocida: van aparte, por si el servidor no los toma. */
    @Query("SELECT id, epoch, eventID, posAge, lat, lon, speed, course, bat, message FROM events WHERE eventID != 1 AND eventID NOT BETWEEN 16 AND 19 AND lat IS NULL ORDER BY epoch, id LIMIT :limit")
    suspend fun nextWithoutPosition(limit: Int): List<QueueRow>

    /** SOS pendientes, tengan o no posición: salen antes que todo lo demás. */
    @Query("SELECT id, epoch, eventID, posAge, lat, lon, speed, course, bat, message FROM events WHERE eventID = 1 AND id NOT IN (:skip) ORDER BY epoch, id LIMIT :limit")
    suspend fun nextSos(skip: List<Long>, limit: Int): List<QueueRow>

    @Query("SELECT id FROM events WHERE eventID BETWEEN 16 AND 19 AND id NOT IN (:skip) ORDER BY epoch, id LIMIT :limit")
    suspend fun nextPhotoIds(skip: List<Long>, limit: Int): List<Long>

    @Query("SELECT id, epoch, eventID, posAge, lat, lon, speed, course, bat, message FROM events WHERE id = :id")
    suspend fun row(id: Long): QueueRow?

    /** JPEG de una foto; null si la fila ya no está. */
    @Query("SELECT photo FROM events WHERE id = :id")
    suspend fun photo(id: Long): ByteArray?

    /** De [ids], los que siguen en la cola (control previo a mandarlos). */
    @Query("SELECT id FROM events WHERE id IN (:ids)")
    suspend fun stillQueued(ids: List<Long>): List<Long>

    @Query("DELETE FROM events WHERE id IN (:ids)")
    suspend fun delete(ids: List<Long>)

    @Query("SELECT COUNT(*) FROM events")
    suspend fun count(): Int

    /**
     * Completa la posición de un registro que todavía no salió. `posAge` queda
     * con los segundos entre el registro y esa posición ([fixEpoch]).
     */
    @Query("UPDATE events SET lat = :lat, lon = :lon, posAge = MIN(255, ABS(:fixEpoch - epoch)) WHERE id IN (:ids) AND lat IS NULL")
    suspend fun fillPosition(ids: List<Long>, lat: Double, lon: Double, fixEpoch: Long): Int

    @Query(
        "SELECT COALESCE(SUM(eventID IN (0, 11)), 0) AS points, " +
            "COALESCE(SUM(eventID NOT IN (0, 11) AND eventID NOT BETWEEN 16 AND 19), 0) AS events, " +
            "COALESCE(SUM(eventID = 1), 0) AS sos, " +
            "COALESCE(SUM(eventID BETWEEN 16 AND 19), 0) AS photos FROM events"
    )
    fun observeCount(): Flow<QueueCount>
}

/** Registros retenidos de una activación anterior (`held_events`). */
@Dao
interface HeldDao {
    /** Toda la cola pasa a retenida, a nombre de [owner]. */
    @Query("INSERT OR REPLACE INTO held_events (id, epoch, eventID, posAge, lat, lon, speed, course, bat, message, photo, owner) SELECT id, epoch, eventID, posAge, lat, lon, speed, course, bat, message, photo, :owner FROM events")
    suspend fun copyQueue(owner: String)

    @Query("DELETE FROM events")
    suspend fun clearQueue()

    @Query("SELECT DISTINCT owner FROM held_events")
    suspend fun owners(): List<String>

    /** Lo de [owner] vuelve a la cola con su mismo id. */
    @Query("INSERT OR REPLACE INTO events (id, epoch, eventID, posAge, lat, lon, speed, course, bat, message, photo) SELECT id, epoch, eventID, posAge, lat, lon, speed, course, bat, message, photo FROM held_events WHERE owner = :owner")
    suspend fun copyBack(owner: String)

    @Query("DELETE FROM held_events WHERE owner = :owner")
    suspend fun delete(owner: String)

    /** Un 200 que llegó cuando ya estaban retenidos. */
    @Query("DELETE FROM held_events WHERE id IN (:ids)")
    suspend fun deleteIds(ids: List<Long>)

    @Query("SELECT COUNT(*) FROM held_events")
    suspend fun count(): Int
}

@Dao
interface ConfigDao {
    @Query("SELECT value FROM config WHERE name = :name")
    suspend fun get(name: String): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(row: ConfigEntity)

    /** Baja al disco lo escrito, antes de borrar el original de una credencial. */
    @RawQuery
    suspend fun run(query: SupportSQLiteQuery): Int

    @Query("DELETE FROM config WHERE name IN (:names)")
    suspend fun remove(names: List<String>)
}
