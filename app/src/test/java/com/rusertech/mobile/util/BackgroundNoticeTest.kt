package com.rusertech.mobile.util

import com.rusertech.mobile.util.RebootCutPolicy.Cause
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BackgroundNoticeTest {
    private fun cut(
        wasTracking: Boolean = true, tracked: Int? = 10, notified: Int? = 10, current: Int? = 11,
        autostart: Boolean? = false, uptimeMs: Long = 60_000L, gapMs: Long? = 60_000L
    ) = RebootCutPolicy.cause(wasTracking, tracked, notified, current, autostart, uptimeMs, gapMs)

    @Test fun rebootWithoutAutostartIsACut() = assertEquals(Cause.BLOCKED, cut())

    @Test fun sameBootIsNotACut() = assertEquals(Cause.NONE, cut(current = 10))

    @Test fun withoutTrackingThereIsNothingToCut() = assertEquals(Cause.NONE, cut(wasTracking = false))

    @Test fun theSystemNotifiedThisBoot() = assertEquals(Cause.NONE, cut(notified = 11))

    @Test fun firstRunOrUnreadableBootIsNotACut() {
        assertEquals(Cause.NONE, cut(tracked = null))
        assertEquals(Cause.NONE, cut(current = null))
    }

    /** El conductor abrió la app antes de que el sistema avisara. */
    @Test fun withAutostartItWouldHaveResumed() = assertEquals(Cause.NONE, cut(autostart = true))

    @Test fun unknownPermissionWaitsForTheBootNotice() {
        assertEquals(Cause.NONE, cut(autostart = null, uptimeMs = RebootCutPolicy.BOOT_NOTICE_MARGIN_MS - 1))
        assertEquals(Cause.BLOCKED, cut(autostart = null, uptimeMs = RebootCutPolicy.BOOT_NOTICE_MARGIN_MS))
    }

    /** Con PIN, el sistema avisa recién al desbloquear: volvió solo, pero hubo un hueco. */
    @Test fun aLongGapWithoutUnlockingIsTold() {
        val long = RebootCutPolicy.LOCKED_MIN_GAP_MS
        assertEquals(Cause.LOCKED, cut(notified = 11, gapMs = long))
        assertEquals(Cause.LOCKED, cut(autostart = true, gapMs = long))
        assertEquals("un reinicio normal no molesta", Cause.NONE, cut(notified = 11, gapMs = long - 1))
        assertEquals(Cause.NONE, cut(notified = 11, gapMs = null))
        assertEquals("sin permiso, la causa es esa", Cause.BLOCKED, cut(gapMs = long))
    }

    private fun notice(
        oem: Boolean = true, revoked: Boolean = false, credential: Boolean = false,
        unsent: Boolean = false, cut: Boolean = false, locked: Boolean = false, late: Boolean = false, autostart: Boolean? = true
    ) = BackgroundNotice.choose(oem, revoked, credential, unsent, if (cut || locked) RebootCut(1L, 2L, blocked = cut) else null, late, autostart)

    @Test fun oneNoticeAtATimeInOrder() {
        assertEquals(BackgroundNotice.UNSENT, notice(unsent = true, cut = true, late = true, autostart = false))
        assertEquals(BackgroundNotice.REBOOT_CUT, notice(cut = true, late = true, autostart = false))
        assertEquals(BackgroundNotice.LATE, notice(late = true, autostart = false))
        assertEquals(BackgroundNotice.LATE, notice(late = true, locked = true))
        assertEquals(BackgroundNotice.REBOOT_LOCKED, notice(locked = true))
        assertEquals(BackgroundNotice.AUTOSTART_OFF, notice(autostart = false))
        assertNull(notice())
    }

    @Test fun autostartOnClosesTheCut() = assertNull(notice(cut = true, autostart = true))

    @Test fun credentialProblemHidesOnlyDelivery() {
        assertNull(notice(credential = true, unsent = true, late = true))
        assertEquals(BackgroundNotice.REBOOT_CUT, notice(credential = true, unsent = true, cut = true, autostart = null))
        assertNull(notice(revoked = true, unsent = true, cut = true, autostart = false))
    }

    @Test fun oldPositionIsNotShownAsCurrent() {
        assertNull(FixStaleness.staleMinutes(hasFix = false, ageSeconds = null))
        assertNull(FixStaleness.staleMinutes(hasFix = true, ageSeconds = 60))
        assertEquals(1L, FixStaleness.staleMinutes(hasFix = true, ageSeconds = 61))
        assertEquals(4L, FixStaleness.staleMinutes(hasFix = true, ageSeconds = 270))
        assertEquals("antigüedad desconocida", 0L, FixStaleness.staleMinutes(hasFix = true, ageSeconds = null))
    }

    /** Un corte medido se avisa en cualquier marca; lo demás, solo en las que cierran apps. */
    @Test fun otherBrands() {
        assertNull(notice(oem = false, unsent = true, late = true, autostart = null))
        assertEquals(BackgroundNotice.REBOOT_CUT, notice(oem = false, cut = true, autostart = null))
    }
}
