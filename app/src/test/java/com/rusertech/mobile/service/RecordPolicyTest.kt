package com.rusertech.mobile.service

import com.rusertech.mobile.domain.model.OperationalConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Timer de generación: un registro cada 30 s, ni antes ni después. */
class RecordPolicyTest {
    @Test fun neverBeforeThirtySeconds() {
        assertFalse(RecordPolicy.isDue(0))
        assertFalse(RecordPolicy.isDue(29_999, samplingMs = 25_000))
        assertTrue(RecordPolicy.isDue(30_000))
    }

    /** Dormido no hay ciclo: se usa el fix que cae más cerca de los 30 s. */
    @Test fun dozingUsesTheNearestFix() {
        fun due(elapsedMs: Long, samplingMs: Long) = RecordPolicy.isDue(elapsedMs, samplingMs, dozing = true)
        // Camión: un fix cada 25 s.
        assertFalse(due(1_000, 25_000))
        assertTrue(due(25_000, 25_000))
        // Custodia: cada 15 s. Con el primero sería un registro cada 15 s.
        assertFalse(due(15_000, 15_000))
        assertTrue(due(29_900, 15_000))
    }

    /** El servidor guarda uno solo por segundo: dos posiciones nunca llevan la misma hora. */
    @Test fun twoRecordsNeverShareTheSecond() {
        assertEquals(1_001L, RecordPolicy.uniqueEpoch(1_000, lastEpoch = 1_000))
        assertEquals(1_002L, RecordPolicy.uniqueEpoch(1_000, lastEpoch = 1_001))
        assertEquals(1_030L, RecordPolicy.uniqueEpoch(1_030, lastEpoch = 1_000))
        // El reloj se corrigió hacia atrás: vale la hora nueva.
        assertEquals(500L, RecordPolicy.uniqueEpoch(500, lastEpoch = 1_000))
    }

    /** Las demoras de cada registro no se acumulan: 100 registros en 50 minutos justos. */
    @Test fun smallDelaysDoNotDrift() {
        var start = 0L
        repeat(100) { i -> start = RecordPolicy.nextStart(start, start + 30_000 + i % 5 * 300L) }
        assertEquals(3_000_000L, start)
    }

    /** Muy tarde, o antes de tiempo (una posición urgente): la cuenta arranca de nuevo. */
    @Test fun otherwiseTheCountRestarts() {
        assertEquals(95_000L, RecordPolicy.nextStart(0, 95_000))
        assertEquals(12_000L, RecordPolicy.nextStart(0, 12_000))
    }

    @Test fun alarmPace() {
        assertEquals(OperationalConfig.RECORD_INTERVAL_MS, RecordPolicy.alarmIntervalMs(quotaApplies = false, canBeExact = false))
        assertEquals(60_000L, RecordPolicy.alarmIntervalMs(quotaApplies = true, canBeExact = true))
        assertEquals(540_000L, RecordPolicy.alarmIntervalMs(quotaApplies = true, canBeExact = false))
    }
}
