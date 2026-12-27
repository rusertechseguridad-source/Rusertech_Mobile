package com.rusertech.mobile.service

import com.rusertech.mobile.domain.model.OperationalConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Un registro cada 30 s: con señal, una posición y no un latido. */
class RecordPolicyTest {
    private fun save(moving: Boolean = false, elapsed: Long, sampling: Long = 25_000L, heartbeat: Boolean = false) =
        RecordPolicy.shouldSave(moving, elapsed, sampling, heartbeat)

    @Test fun movingAlwaysSaves() = assertTrue(save(moving = true, elapsed = 0))

    @Test fun firstFixAfterAHeartbeatIsSaved() = assertTrue(save(elapsed = 1_000L, heartbeat = true))

    @Test fun stillSkipsAFixTooClose() = assertFalse(save(elapsed = 1_000L))

    /** Quieto con señal nunca se llega a los 30 s sin guardar una posición. */
    @Test fun stillWithSignalNeverNeedsAHeartbeat() {
        for (sampling in listOf(5_000L, 15_000L, OperationalConfig().intervalIdleMs)) {
            var last = 0L
            var now = 0L
            repeat(200) { i ->
                // Entrega con el atraso habitual de Fused.
                now += sampling + (i % 4) * 700L
                assertTrue("muestreo $sampling", now - last <= OperationalConfig.RECORD_INTERVAL_MS)
                if (save(elapsed = now - last, sampling = sampling)) last = now
            }
        }
    }

    @Test fun alarmPace() {
        assertEquals(30_000L, RecordPolicy.alarmIntervalMs(quotaApplies = false, canBeExact = false))
        assertEquals(60_000L, RecordPolicy.alarmIntervalMs(quotaApplies = true, canBeExact = true))
        assertEquals(540_000L, RecordPolicy.alarmIntervalMs(quotaApplies = true, canBeExact = false))
    }
}
