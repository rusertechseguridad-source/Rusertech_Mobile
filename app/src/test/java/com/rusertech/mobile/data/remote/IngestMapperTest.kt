package com.rusertech.mobile.data.remote

import com.rusertech.mobile.data.remote.api.IngestMapper
import com.rusertech.mobile.data.remote.api.IngestPoint
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class IngestMapperTest {
    // Misma configuración que NetworkModule.provideJson().
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

    @Test
    fun `posicion con el formato del ejemplo del servidor`() {
        val p = IngestMapper.position(
            assetId = 38L,
            fixTimeMs = java.time.Instant.parse("2026-12-09T23:48:55.734Z").toEpochMilli(),
            latitude = -37.4755549, longitude = -69.353244,
            speedMs = 2.78f, headingDeg = 123.4f, batteryPct = 65
        )
        assertEquals(38L, p.assetId)
        assertEquals("2026-12-09T23:48:55Z", p.datetime)
        assertEquals(0, p.eventID)
        assertEquals(-37.47555, p.lat, 0.0)
        assertEquals(-69.35324, p.lon, 0.0)
        assertEquals(10, p.speed)
        assertEquals(123, p.course)
        assertEquals(if (IngestMapper.BATTERY_NEGATIVE) -65 else 65, p.bat)
    }

    @Test
    fun `rumbo y bateria fuera de rango no se envian`() {
        assertEquals(0, IngestMapper.course(359.8f))
        assertNull(IngestMapper.course(-1f))
        assertNull(IngestMapper.course(Float.NaN))
        assertNull(IngestMapper.battery(-1))
        assertNull(IngestMapper.battery(null))
        assertNull(IngestMapper.battery(101))
    }

    @Test
    fun `los campos null no viajan en el JSON`() {
        val text = json.encodeToString(
            kotlinx.serialization.builtins.ListSerializer(IngestPoint.serializer()),
            listOf(IngestPoint(assetId = 38L, datetime = "2026-12-09T23:48:55Z", eventID = 0, lat = -37.47555, lon = -69.35324, speed = 0))
        )
        val obj = json.parseToJsonElement(text).jsonArray[0].jsonObject
        assertEquals("38", obj["assetID"]!!.jsonPrimitive.content)
        assertFalse(obj["assetID"]!!.jsonPrimitive.isString)
        assertFalse(obj.containsKey("asset"))
        assertFalse(obj.containsKey("bat"))
        assertFalse(obj.containsKey("course"))
    }

    @Test
    fun `cada evento de la app tiene un eventID unico y distinto de posicion y latido`() {
        val ids = com.rusertech.mobile.domain.model.EventType.entries.map { IngestMapper.eventId(it.code) }
        assertFalse(ids.contains(null))
        assertEquals(ids.size, ids.toSet().size)
        assertFalse(ids.contains(IngestMapper.EVENT_POSITION))
        assertFalse(ids.contains(IngestMapper.EVENT_HEARTBEAT))
        assertEquals(1, IngestMapper.eventId("MOB_SOS"))
    }

    @Test
    fun `evento y latido sin velocidad ni rumbo`() {
        val e = IngestMapper.event(38L, 1, 0L, -34.6, -58.4, 50)
        assertEquals(1, e.eventID)
        assertNull(e.speed)
        assertNull(e.course)
        val h = IngestMapper.heartbeat(38L, 61_000L, -34.6, -58.4, null)
        assertEquals(IngestMapper.EVENT_HEARTBEAT, h.eventID)
        assertEquals("1970-01-01T00:01:01Z", h.datetime)
        assertNull(h.bat)
    }

    @Test
    fun `auth viaja en el campo auth`() {
        val obj = json.parseToJsonElement(
            json.encodeToString(com.rusertech.mobile.data.remote.api.AuthRequest.serializer(), com.rusertech.mobile.data.remote.api.AuthRequest("x"))
        ).jsonObject
        assertEquals("x", obj["auth"]!!.jsonPrimitive.content)
        assertFalse(obj.containsKey("cred"))
    }
}
