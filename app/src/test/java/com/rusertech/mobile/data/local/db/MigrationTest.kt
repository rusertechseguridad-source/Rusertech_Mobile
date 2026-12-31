package com.rusertech.mobile.data.local.db

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.rusertech.mobile.di.MIGRATION_7_8
import com.rusertech.mobile.di.MIGRATION_9_10
import com.rusertech.mobile.di.MIGRATION_8_9
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * De la versión 7 (la instalada hoy) a la actual: lo pendiente pasa a la cola con
 * el formato de envío y no se pierde ninguna fila. Room además compara el
 * esquema resultante con el declarado al abrir la base.
 */
@RunWith(RobolectricTestRunner::class)
class MigrationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val name = "migracion.db"
    private lateinit var db: AppDatabase

    @After fun teardown() { db.close(); context.deleteDatabase(name) }

    private fun createV7(fill: (SQLiteDatabase) -> Unit) = create(7, fill)

    private fun create(version: Int, fill: (SQLiteDatabase) -> Unit) {
        val file = context.getDatabasePath(name).apply { parentFile!!.mkdirs() }
        val schema = JSONObject(File("schemas/com.rusertech.mobile.data.local.db.AppDatabase/$version.json").readText())
            .getJSONObject("database")
        SQLiteDatabase.openOrCreateDatabase(file, null).use { sql ->
            val entities = schema.getJSONArray("entities")
            for (i in 0 until entities.length()) {
                val e = entities.getJSONObject(i)
                val table = e.getString("tableName")
                sql.execSQL(e.getString("createSql").replace("\${TABLE_NAME}", table))
                val indices = e.getJSONArray("indices")
                for (k in 0 until indices.length()) {
                    sql.execSQL(indices.getJSONObject(k).getString("createSql").replace("\${TABLE_NAME}", table))
                }
            }
            val setup = schema.getJSONArray("setupQueries")
            for (i in 0 until setup.length()) sql.execSQL(setup.getString(i))
            fill(sql)
            sql.version = version
        }
        db = Room.databaseBuilder(context, AppDatabase::class.java, name)
            .addMigrations(MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10).allowMainThreadQueries().build()
    }

    private fun SQLiteDatabase.point(id: Int, synced: Int, heartbeat: Int = 0, age: String = "NULL", battery: Int = 80) = execSQL(
        "INSERT INTO pending_locations (id, latitude, longitude, accuracy, speed, heading, altitude, battery, timestamp, isSynced, isHeartbeat, fixAgeSeconds) " +
            "VALUES ($id, -34.6123456, -58.4, 5, 10, 359.8, 0, $battery, ${1_700_000_000_000L + id * 1000}, $synced, $heartbeat, $age)"
    )

    private fun SQLiteDatabase.event(id: Int, type: String, synced: Int, awaiting: Int = 0, notes: String = "") = execSQL(
        "INSERT INTO tracking_events (id, type, latitude, longitude, timestamp, notes, metadataJson, isSynced, awaitingFix) " +
            "VALUES ($id, '$type', ${if (awaiting == 1) 0 else -34.6}, ${if (awaiting == 1) 0 else -58.4}, 1700000050000, '$notes', '{}', $synced, $awaiting)"
    )

    @Test fun pendingRowsMoveToTheQueue() = runBlocking {
        createV7 { sql ->
            sql.point(1, synced = 1)
            sql.point(2, synced = 0)
            sql.point(3, synced = 0, heartbeat = 1, age = "9000", battery = -1)
            sql.event(1, "MOB_SOS", synced = 0, awaiting = 1)
            sql.event(2, "MOB_CHKPT", synced = 0, notes = "peaje")
            sql.event(3, "MOB_STOP", synced = 1)
            sql.execSQL("INSERT INTO pending_attachments (id, localPath, type, notes, latitude, longitude, timestamp, isUploaded) VALUES (1, '/x.jpg', 'OTHER', '', 0, 0, 1700000000000, 0)")
        }
        val queue = db.queueDao().nextLight(emptyList(), 50)
        assertEquals(listOf(1, 1, 103), queue.map { it.eventID })

        val point = queue[0]
        assertEquals(1_700_000_002L, point.epoch)
        assertEquals(-34.61235, point.lat!!, 1e-9)
        assertEquals(36, point.speed)
        assertEquals(0, point.course)
        assertEquals(-80, point.bat)
        assertEquals(0, point.posAge)

        val heartbeat = queue[1]
        assertEquals(255, heartbeat.posAge)
        assertNull(heartbeat.speed)
        assertNull(heartbeat.bat)
        assertEquals("peaje", queue[2].message)

        val sos = db.queueDao().nextSos(emptyList(), 10).single()
        assertEquals(2, sos.eventID)
        assertNull(sos.lat)
        assertEquals(255, sos.posAge)

        // Nada se borró, y un 200 marca exactamente la fila que corresponde.
        assertEquals(3, db.locationDao().getTrackSince(0).size)
        assertEquals("la foto espera su archivo", 1, db.attachmentDao().getNotQueued().size)
        db.queueDao().delete(listOf(point.id)); db.locationDao().markSynced(listOf(point.id)); db.eventDao().markSynced(listOf(point.id))
        assertEquals(listOf(3L), db.locationDao().getUnsynced().map { it.id })
        assertEquals(setOf(1L, 2L), db.eventDao().getUnsynced().map { it.id }.toSet())
        // La cola sigue numerando después de lo migrado.
        val next = db.queueDao().insert(QueueEntity(epoch = 1, eventID = 1, posAge = 0, lat = 0.0, lon = 0.0, speed = 0, course = 0, bat = 0))
        assertTrue(next > sos.id)
    }

    @Test fun emptyDatabaseMigrates() = runBlocking {
        createV7 { }
        assertEquals(0, db.queueDao().count())
        db.configDao().put(ConfigEntity("a", "1")); db.configDao().put(ConfigEntity("a", "2"))
        assertEquals("2", db.configDao().get("a"))
        assertEquals(0, db.heldDao().count())
    }

    /** De la 9: lo que falta enviar, y lo retenido de otro cliente, pasa a los números nuevos. */
    @Test fun pendingRowsGetTheNewEventNumbers() = runBlocking {
        val old = listOf(0, 1, 2, 3, 10, 11, 16, 19)
        create(9) { sql ->
            old.forEachIndexed { i, id ->
                sql.execSQL("INSERT INTO events (id, epoch, eventID) VALUES (${i + 1}, ${1_700_000_000 + i}, $id)")
                sql.execSQL("INSERT INTO held_events (id, owner, epoch, eventID) VALUES (${i + 1}, 'x', ${1_700_000_000 + i}, $id)")
            }
        }
        val expected = listOf(1, 2, 102, 103, 110, 1, 116, 119)
        assertEquals(expected, (1L..8L).map { db.queueDao().row(it)!!.eventID })
        db.query("SELECT eventID FROM held_events ORDER BY id", null).use { c ->
            assertEquals(expected, buildList { while (c.moveToNext()) add(c.getInt(0)) })
        }
        assertEquals("el SOS sigue saliendo primero", 2L, db.queueDao().nextSos(emptyList(), 10).single().id)
    }
}
