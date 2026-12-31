package com.rusertech.mobile.data.remote

import com.rusertech.mobile.data.remote.api.PendingTrip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Lista de viajes que manda el servidor (`GET /trip`). */
class PendingTripTest {
    private val json = com.rusertech.mobile.di.NetworkModule.provideJson()
    private fun parse(text: String) = PendingTrip.parseList(json, text)

    @Test fun enabledFirstThenByDate() {
        val trips = parse("""[
            {"tripID":"3","enabled":false,"destination":"Salta","scheduledAt":"2027-01-09T11:00:00Z"},
            {"tripID":2,"enabled":false,"origin":"Rosario","destination":"Mendoza","scheduledAt":"2027-01-06T11:00:00Z"},
            {"tripID":"1","operationType":"trip","enabled":true,"plate":"AB123CD","origin":"Rosario","destination":"Córdoba","scheduledAt":"2027-01-10T11:00:00Z","extra":1}
        ]""")!!
        assertEquals(listOf("1", "2", "3"), trips.map { it.id })
        assertEquals("AB123CD", trips[0].plate)
        assertEquals(1_799_578_800_000L, trips[0].scheduledAt)
        assertFalse(trips[1].enabled)
    }

    /** Sin un `true` claro queda en gris; sin id no se puede iniciar y se saltea. */
    @Test fun incompleteRowsAreSafe() {
        val trips = parse("""[{"tripID":"1"},{"enabled":true},{"tripID":null,"enabled":true},7,{"tripID":"1","enabled":true},{"tripID":"4","enabled":null,"scheduledAt":"mañana","operationType":"free"}]""")!!
        assertEquals(listOf("1", "4"), trips.map { it.id })
        assertTrue(trips.none { it.enabled })
        assertTrue(trips[1].isFree)
        assertNull(trips[1].scheduledAt)
    }

    /** PostgreSQL escribe la hora con huso: Android 11 no la lee con `Instant.parse`. */
    @Test fun theDateCanComeWithAnOffset() {
        val trips = parse("""[{"tripID":"1","scheduledAt":"2027-01-10T11:00:00+00:00"},{"tripID":"2","scheduledAt":"2027-01-10T08:00:00-03:00"}]""")!!
        assertEquals(listOf(1_799_578_800_000L, 1_799_578_800_000L), trips.map { it.scheduledAt })
    }

    @Test fun emptyListIsNotTheSameAsNoAnswer() {
        assertEquals(emptyList<PendingTrip>(), parse("[]"))
        assertEquals(emptyList<PendingTrip>(), parse("null"))
        for (text in listOf("", "<html>", """{"error":"x"}""", "ok", """[{"tripId":"1"}]""")) assertNull(text, parse(text))
    }
}
