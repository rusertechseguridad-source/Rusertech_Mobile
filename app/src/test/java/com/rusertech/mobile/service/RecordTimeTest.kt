package com.rusertech.mobile.service

import android.location.Location
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Hora de cada registro: la del GPS, aunque el reloj del teléfono esté corrido. */
@RunWith(RobolectricTestRunner::class)
class RecordTimeTest {
    private val gps = 1_800_000_000_000L
    private val fix = Location("gps").apply { time = gps }
    private val minute = 60_000L

    @Test fun theFixAgesButTheTimeFollows() {
        assertEquals(gps + 30_000, TrackingService.recordTime(fix, 30_000, gps + 30_000))
        // Reloj 2 min adelantado: manda la hora GPS.
        assertEquals(gps + 30_000, TrackingService.recordTime(fix, 30_000, gps + 30_000 + 2 * minute))
    }

    /** Reloj 10 min atrasado: el mismo criterio con el fix nuevo o viejo, sin saltos. */
    @Test fun aSlowClockNeverMakesTheTimeJump() {
        for (age in listOf(0L, 4 * minute, 6 * minute, 20 * minute)) {
            val phone = gps + age - 10 * minute
            assertEquals(phone, TrackingService.recordTime(fix, age, phone))
        }
    }

    @Test fun withoutAUsableFixTimeThePhoneIsUsed() {
        assertEquals(gps, TrackingService.recordTime(fix, null, gps))
        assertEquals(gps, TrackingService.recordTime(Location("gps"), 0, gps))
    }
}
