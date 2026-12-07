package com.rusertech.mobile.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * A1: antigüedad del fix que reutiliza un heartbeat. Con el instante
 * monotónico no depende de la hora del teléfono ni de la ventana de 24 h de
 * fixTimestamp; nunca devuelve 0 por un dato inválido.
 */
class FixAgeTest {
    private val hourMs = 3_600_000L
    private val nowNs = 500L * hourMs * 1_000_000L
    private val nowMs = 1_800_000_000_000L

    private fun ns(ms: Long) = ms * 1_000_000L

    @Test fun `fix de 25 h - informa 25 h, no 0`() {
        val age = TrackingService.fixAgeMs(nowNs - ns(25 * hourMs), nowNs, nowMs - 25 * hourMs, nowMs)
        assertEquals(25 * hourMs, age)
    }

    @Test fun `reloj del telefono adelantado - el monotonico no se entera`() {
        // El fix es de hace 30 s; el teléfono adelanta 10 min.
        val age = TrackingService.fixAgeMs(nowNs - ns(30_000), nowNs, nowMs - 30_000, nowMs + 600_000)
        assertEquals(30_000L, age)
    }

    @Test fun `reloj del telefono atrasado - el monotonico no se entera`() {
        val age = TrackingService.fixAgeMs(nowNs - ns(30_000), nowNs, nowMs - 30_000, nowMs - 600_000)
        assertEquals(30_000L, age)
    }

    @Test fun `sin instante monotonico - se usa la hora del telefono`() {
        assertEquals(90_000L, TrackingService.fixAgeMs(0L, nowNs, nowMs - 90_000, nowMs))
    }

    @Test fun `antiguedad negativa o sin ningun instante - null`() {
        assertNull(TrackingService.fixAgeMs(nowNs + ns(1_000), nowNs, nowMs, nowMs))
        assertNull(TrackingService.fixAgeMs(0L, nowNs, nowMs + 60_000, nowMs))
        assertNull(TrackingService.fixAgeMs(0L, nowNs, 0L, nowMs))
    }
}
