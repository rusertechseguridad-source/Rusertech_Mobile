package com.rusertech.mobile.util

import org.junit.Assert.assertEquals
import org.junit.Test

class EventoTest {
    private val values = Evento::class.java.declaredFields
        .filter { it.name.startsWith("EVENTO_") }
        .associate { it.isAccessible = true; it.name to it.getInt(null) }

    @Test fun cersatTableIsCompleteAndNothingRepeats() {
        assertEquals((1..28).toList(), values.values.filter { it <= 100 }.sorted())
        assertEquals(values.size, values.values.toSet().size)
    }

    @Test fun numbersOfTheProtocol() {
        assertEquals(1, Evento.EVENTO_POSICION)
        assertEquals(2, Evento.EVENTO_PANICO)
        assertEquals(13, Evento.EVENTO_FRENADA_BRUSCA)
        assertEquals(28, Evento.EVENTO_DETECCION_JAMMING)
    }
}
