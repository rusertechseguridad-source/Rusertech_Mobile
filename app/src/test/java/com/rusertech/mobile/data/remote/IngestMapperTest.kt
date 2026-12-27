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
    // La misma configuración que usa la app (explicitNulls = false: lo null no se envía).
    private val json = com.rusertech.mobile.di.NetworkModule.provideJson()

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
    fun `evento con la velocidad y el rumbo de la posicion cercana`() {
        val e = IngestMapper.event(38L, 2, 0L, -34.6, -58.4, 50, speedMs = 10f, headingDeg = 359.6f)
        assertEquals(36, e.speed)
        assertEquals(0, e.course)
    }

    @Test
    fun `auth viaja en el campo auth`() {
        val obj = json.parseToJsonElement(
            json.encodeToString(com.rusertech.mobile.data.remote.api.AuthRequest.serializer(), com.rusertech.mobile.data.remote.api.AuthRequest("x"))
        ).jsonObject
        assertEquals("x", obj["auth"]!!.jsonPrimitive.content)
        assertFalse(obj.containsKey("cred"))
    }

    @Test
    fun `la foto viaja en photo en base64 y sin foto el campo no se envia`() {
        val jpeg = byteArrayOf(1, 2, 3)
        val p = IngestMapper.photo(38L, "CARGO_START", 0L, -34.6, -58.4, 50, jpeg)
        assertEquals(16, p.eventID)
        assertEquals("AQID", p.photo)
        val withPhoto = json.parseToJsonElement(
            json.encodeToString(kotlinx.serialization.builtins.ListSerializer(IngestPoint.serializer()), listOf(p))
        ).jsonArray[0].jsonObject
        assertEquals("AQID", withPhoto["photo"]!!.jsonPrimitive.content)
        assertFalse(withPhoto.containsKey("pic"))
        val e = IngestMapper.event(38L, 1, 0L, -34.6, -58.4, 50)
        val noPhoto = json.parseToJsonElement(
            json.encodeToString(kotlinx.serialization.builtins.ListSerializer(IngestPoint.serializer()), listOf(e))
        ).jsonArray[0].jsonObject
        assertFalse(noPhoto.containsKey("photo"))
    }

    @Test
    fun `cada tipo de foto tiene su eventID, distinto de los eventos`() {
        assertEquals(17, IngestMapper.photoId("CARGO_END"))
        assertEquals(18, IngestMapper.photoId("INCIDENT"))
        assertEquals(19, IngestMapper.photoId("OTHER"))
        assertEquals(19, IngestMapper.photoId("DESCONOCIDO"))
        val ids = com.rusertech.mobile.domain.model.AttachmentType.entries.map { IngestMapper.photoId(it.code) }
        assertEquals(ids.size, ids.toSet().size)
        assertFalse(ids.any { it in IngestMapper.EVENT_IDS.values })
    }
}
