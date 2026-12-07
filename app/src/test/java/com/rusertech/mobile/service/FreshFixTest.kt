package com.rusertech.mobile.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A1: un fix solo cuenta como posición actual de un evento manual si tiene a
 * lo sumo 2 minutos (reloj monotónico). Más viejo, el evento sale marcado
 * como posición vieja.
 */
class FreshFixTest {
    private val maxAgeMs = TrackingService.FRESH_FIX_MAX_AGE_MS
    private val now = 10_000_000_000_000L  // ~2,8 h desde el arranque, en ns

    private fun fixAgo(ms: Long) = now - ms * 1_000_000L

    @Test fun `fix de recién es actual`() {
        assertTrue(TrackingService.isFixFresh(fixAgo(0), now, maxAgeMs))
    }

    @Test fun `fix de hace 30 s es actual`() {
        assertTrue(TrackingService.isFixFresh(fixAgo(30_000), now, maxAgeMs))
    }

    @Test fun `fix de exactamente 2 min es actual`() {
        assertTrue(TrackingService.isFixFresh(fixAgo(120_000), now, maxAgeMs))
    }

    @Test fun `fix de 2 min y 1 ms es viejo`() {
        assertFalse(TrackingService.isFixFresh(fixAgo(120_001), now, maxAgeMs))
    }

    @Test fun `fix de hace 20 min es viejo`() {
        assertFalse(TrackingService.isFixFresh(fixAgo(20 * 60_000L), now, maxAgeMs))
    }

    @Test fun `fix sin instante monotónico es viejo`() {
        assertFalse(TrackingService.isFixFresh(0L, now, maxAgeMs))
    }

    @Test fun `fix posterior a ahora no se toma como actual`() {
        assertFalse(TrackingService.isFixFresh(now + 1_000_000L, now, maxAgeMs))
    }
}
