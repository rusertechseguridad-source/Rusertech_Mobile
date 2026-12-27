package com.rusertech.mobile.data.local.db

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Borrados: nunca se va algo sin enviar ni lo del recorrido en curso. */
@RunWith(RobolectricTestRunner::class)
class PurgeTest {
    private lateinit var db: AppDatabase

    @Before fun setup() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
    }
    @After fun teardown() { db.close() }

    private suspend fun point(auth: String?, synced: Boolean, speed: Float = 0f, accuracy: Float = 5f) =
        db.locationDao().insert(LocationEntity(latitude = 0.0, longitude = 0.0, accuracy = accuracy, speed = speed,
            heading = 0f, altitude = 0.0, battery = 50, timestamp = 1_000L, isSynced = synced, authorizationId = auth))

    private suspend fun left() = db.locationDao().getTrackSince(0).map { it.id }

    @Test fun keepsCurrentRunAndUnsent() = runTest {
        val current = point("A", synced = true)
        point("B", synced = true)
        val unsent = point("B", synced = false)
        point(null, synced = true)
        val last = point("B", synced = true)
        db.locationDao().purgeSyncedOutside("A")
        assertEquals(listOf(current, unsent, last), left())
    }

    @Test fun withoutRunKeepsUnsentAndLastPosition() = runTest {
        val unsent = point("A", synced = false)
        point("A", synced = true)
        val last = point("A", synced = true)
        db.locationDao().purgeSyncedOutside(null)
        assertEquals(listOf(unsent, last), left())
    }

    @Test fun photosOfOtherRunsGoOnlyIfUploaded() = runTest {
        suspend fun photo(auth: String, uploaded: Boolean) = db.attachmentDao().insert(AttachmentEntity(
            localPath = "", type = "other", latitude = 0.0, longitude = 0.0, timestamp = 1L,
            isUploaded = uploaded, authorizationId = auth))
        val current = photo("A", true)
        photo("B", true)
        val pending = photo("B", false)
        db.attachmentDao().purgeUploadedOutside("A")
        assertEquals(setOf(current, pending), db.attachmentDao().getRecent().first().map { it.id }.toSet())
    }

    /** Lo enviado dura 24 h aunque el recorrido siga abierto; lo pendiente, siempre. */
    @Test fun sentDataLastsADay() = runTest {
        val store = com.rusertech.mobile.data.repository.RecordStore(db)
        val now = 100 * 3_600_000L
        suspend fun event(hoursAgo: Long, synced: Boolean) = db.eventDao().insert(EventEntity(type = "MOB_CHKPT",
            latitude = 0.0, longitude = 0.0, timestamp = now - hoursAgo * 3_600_000L, isSynced = synced, authorizationId = "A"))
        event(25, synced = true)
        val unsent = event(25, synced = false)
        val recent = event(23, synced = true)
        store.purge("A", now)
        assertEquals(setOf(unsent, recent), db.eventDao().getEventsSince(0).map { it.id }.toSet())
        store.purge(null, now)
        assertEquals("sin recorrido, solo lo pendiente", listOf(unsent), db.eventDao().getEventsSince(0).map { it.id })
    }

    /** Un salto del GPS con mala precisión no cuenta para la máxima. */
    @Test fun speedStatsIgnoreBadAccuracyForMax() = runTest {
        point("A", true, speed = 10f)
        point("A", true, speed = 20f)
        point("A", true, speed = 60f, accuracy = 45f)
        point("A", true, speed = 0.1f)
        val s = db.locationDao().observeSpeedStats("A", 0.83f, 30f).first()
        assertEquals(20.0, s.maxMs!!, 0.01)
        assertEquals(10.0, s.minMs!!, 0.01)
    }
}
