package com.rusertech.mobile.data.local.db

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * A1: la antigüedad de una posición vieja (staleAgeSeconds) se mide desde el
 * fix GPS. Un heartbeat se guarda con la hora de emisión y reutiliza un fix
 * anterior, así que su fix es fixAgeSeconds más viejo que la fila.
 */
class FixTimeTest {
    private fun point(timestamp: Long, isHeartbeat: Boolean = false, fixAgeSeconds: Long? = null) =
        LocationEntity(
            latitude = -34.6, longitude = -58.4, accuracy = 10f, speed = 0f, heading = 0f,
            altitude = 0.0, battery = 80, timestamp = timestamp,
            isHeartbeat = isHeartbeat, fixAgeSeconds = fixAgeSeconds
        )

    @Test fun `punto normal - el fix es la hora de la fila`() {
        assertEquals(1_000_000L, point(1_000_000L).fixTimeMs())
    }

    @Test fun `heartbeat - el fix es la hora de la fila menos su antigüedad`() {
        // Heartbeat emitido a los 20 min de perder el GPS, con un fix de hace 15 min.
        val emitted = 10_000_000L
        assertEquals(emitted - 900_000L, point(emitted, isHeartbeat = true, fixAgeSeconds = 900).fixTimeMs())
    }

    @Test fun `heartbeat sin antigüedad registrada - el fix no se conoce`() {
        // Nunca se presenta como reciente: la hora de la fila es la de emisión.
        assertNull(point(5_000L, isHeartbeat = true, fixAgeSeconds = null).fixTimeMs())
    }
}
