package com.rusertech.mobile.service

import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.rusertech.mobile.data.local.db.LocationEntity
import com.rusertech.mobile.data.local.prefs.UserPreferences
import com.rusertech.mobile.data.repository.LocationRepository
import com.rusertech.mobile.util.OemUtil
import com.rusertech.mobile.util.RebootCut
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RebootWatchTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val prefs = mockk<UserPreferences>(relaxed = true)
    private val locations = mockk<LocationRepository>()
    private val watch = RebootWatch(context, prefs, locations)

    @Before fun setup() {
        mockkObject(OemUtil)
        every { OemUtil.autostartAllowed(any()) } returns false
        Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, 11)
        coEvery { prefs.isTrackingSnapshot() } returns true
        coEvery { locations.lastKnownPoint() } returns null
    }

    @After fun teardown() = unmockkObject(OemUtil)

    private fun marks(tracked: Int?, notified: Int?) {
        coEvery { prefs.bootMarks() } returns UserPreferences.BootMarks(tracked, notified)
    }

    @Test fun aCutIsSavedOnce() = runBlocking {
        marks(10, 10); watch.onTrackingStarting()
        marks(11, 10); watch.onTrackingStarting()
        coVerify(exactly = 1) { prefs.setRebootCut(match { it != null && it.from == null }) }
        coVerify(exactly = 1) { prefs.setTrackedBoot(11) }
    }

    private fun lastRecord(at: Long) {
        coEvery { locations.lastKnownPoint() } returns mockk<LocationEntity> { every { timestamp } returns at }
    }

    @Test fun theCutStartsAtTheLastRecord() = runBlocking {
        marks(10, 10); lastRecord(1_000L); watch.onTrackingStarting()
        coVerify { prefs.setRebootCut(match { it?.from == 1_000L && it.to > 1_000L }) }
    }

    /** Con la hora del teléfono atrasada, el inicio no se muestra. */
    @Test fun aRecordFromTheFutureHasNoStart() = runBlocking {
        marks(10, 10); lastRecord(Long.MAX_VALUE); watch.onTrackingStarting()
        coVerify { prefs.setRebootCut(match { it != null && it.from == null }) }
    }

    @Test fun anUnreadableBaseStillWarnsAndMarksTheBoot() = runBlocking {
        marks(10, 10); coEvery { locations.lastKnownPoint() } throws android.database.sqlite.SQLiteException("base")
        watch.onTrackingStarting()
        coVerify { prefs.setRebootCut(match { it != null && it.from == null }) }
        coVerify { prefs.setTrackedBoot(11) }
    }

    @Test fun resumedByTheSystemIsNotACut() = runBlocking {
        marks(10, 11); watch.onTrackingStarting()
        coVerify(exactly = 0) { prefs.setRebootCut(any()) }
        coVerify { prefs.setTrackedBoot(11) }
    }

    @Test fun theBootNoticeIsSaved() = runBlocking {
        every { prefs.rebootCut } returns flowOf(null)
        watch.onBootNotified()
        coVerify { prefs.setNotifiedBoot(11) }
        coVerify(exactly = 0) { prefs.setRebootCut(any()) }
    }

    /** El conductor le ganó de mano al aviso del sistema: no era un bloqueo. */
    @Test fun aLateBootNoticeRemovesAFalseBlock() = runBlocking {
        // El teléfono simulado "arrancó" hace 100 ms: con margen, el corte es de este arranque.
        val now = System.currentTimeMillis() + 60_000L
        every { prefs.rebootCut } returns flowOf(RebootCut(now - 60_000L, now, blocked = true))
        watch.onBootNotified() // permiso apagado: el corte es cierto
        coVerify(exactly = 0) { prefs.setRebootCut(any()) }
        every { OemUtil.autostartAllowed(any()) } returns null
        watch.onBootNotified()
        coVerify(exactly = 1) { prefs.setRebootCut(null) }
    }

    /** Ídem con un hueco largo: se avisa, pero no pide un permiso que no falta. */
    @Test fun aLateBootNoticeKeepsALongGap() = runBlocking {
        val now = System.currentTimeMillis() + 60_000L
        every { prefs.rebootCut } returns flowOf(RebootCut(1L, now, blocked = true))
        every { OemUtil.autostartAllowed(any()) } returns true
        watch.onBootNotified()
        coVerify { prefs.setRebootCut(RebootCut(1L, now, blocked = false)) }
    }

    /** Volvió solo después de horas sin desbloquear: se avisa como tal. */
    @Test fun aLongLockedGapIsSaved() = runBlocking {
        marks(10, 11); lastRecord(1_000L); watch.onTrackingStarting()
        coVerify { prefs.setRebootCut(match { it?.from == 1_000L && !it.blocked }) }
    }

    /** Una falla al anotar no puede frenar el seguimiento. */
    @Test fun aFailureNeverStopsTracking() = runBlocking {
        coEvery { prefs.bootMarks() } throws java.io.IOException("sin espacio")
        watch.onTrackingStarting()
    }
}
