package com.rusertech.mobile.data.repository

import org.junit.Assert.assertEquals
import org.junit.Test

class StaleMetadataTest {

    private val none = emptyMap<String, String>()
    private fun stale(seconds: Long) = mapOf("staleLocation" to "true", "staleAgeSeconds" to seconds.toString())
    private val staleNoAge = mapOf("staleLocation" to "true")

    @Test
    fun `sin fix en memoria, punto guardado de hasta 2 minutos no se marca viejo`() {
        assertEquals(none, EventRepository.staleMetadata(0))
        assertEquals(none, EventRepository.staleMetadata(20_000))
        assertEquals(none, EventRepository.staleMetadata(120_000))
    }

    @Test
    fun `mas de 2 minutos se marca viejo con su antiguedad`() {
        assertEquals(stale(120), EventRepository.staleMetadata(120_001))
        assertEquals(stale(1200), EventRepository.staleMetadata(1_200_000))
    }

    @Test
    fun `antiguedad desconocida se marca vieja sin numero`() {
        assertEquals(staleNoAge, EventRepository.staleMetadata(null))
        assertEquals(staleNoAge, EventRepository.staleMetadata(null, memoryAgeMs = null, memoryPresent = true))
    }

    @Test
    fun `con un fix viejo en memoria no hay gracia y gana la mayor antiguedad`() {
        // La fila es un heartbeat de hace 30 s, pero el fix en memoria tiene 10 min.
        assertEquals(stale(600), EventRepository.staleMetadata(30_000, memoryAgeMs = 600_000, memoryPresent = true))
        // Aunque ambas digan menos de 2 min, si el fix en memoria no se consideró reciente, sale marcado.
        assertEquals(stale(30), EventRepository.staleMetadata(30_000, memoryAgeMs = 10_000, memoryPresent = true))
        // Fila sin antigüedad conocida: se usa la de memoria.
        assertEquals(stale(900), EventRepository.staleMetadata(null, memoryAgeMs = 900_000, memoryPresent = true))
    }
}
