package com.rusertech.mobile.data.remote

import com.rusertech.mobile.data.local.db.QueueRow
import com.rusertech.mobile.data.remote.api.IngestMapper
import com.rusertech.mobile.data.remote.api.IngestPoint
import com.rusertech.mobile.data.remote.api.IngestResponse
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

    private fun row(eventID: Int = 0, lat: Double? = -37.47555, message: String? = null) = QueueRow(
        id = 9, epoch = 1_796_860_135L, eventID = eventID, posAge = 0, lat = lat, lon = lat?.let { -69.35324 },
        speed = 10, course = 123, bat = -65, message = message
    )

    private fun encode(p: IngestPoint) = json.parseToJsonElement(
        json.encodeToString(kotlinx.serialization.builtins.ListSerializer(IngestPoint.serializer()), listOf(p))
    ).jsonArray[0].jsonObject

    @Test
    fun `registro con el formato del servidor`() {
        val p = IngestMapper.record(38L, row())
        assertEquals(38L, p.assetId)
        assertEquals(java.time.Instant.ofEpochSecond(1_796_860_135L).toString(), p.datetime)
        assertEquals(20, p.datetime.length)
        assertEquals(0, p.eventID)
        assertEquals(-37.47555, p.lat!!, 0.0)
        assertEquals(10, p.speed)
        assertEquals(-65, p.bat)
        // El id de la cola y epoch son internos.
        assertEquals(setOf("assetID", "datetime", "eventID", "lat", "lon", "speed", "course", "bat"), encode(p).keys)
    }

    @Test
    fun `message viaja solo si hay texto y posAge todavia no`() {
        val obj = encode(IngestMapper.record(38L, row(message = "Robo: puerta trasera")))
        assertEquals("Robo: puerta trasera", obj["message"]!!.jsonPrimitive.content)
        assertFalse(obj.containsKey("posAge"))
        assertFalse(encode(IngestMapper.record(38L, row())).containsKey("message"))
    }

    @Test
    fun `respuesta del servidor`() {
        val body = json.decodeFromString(IngestResponse.serializer(), """{"accepted":1,"elapsedMs":35}""")
        assertEquals(1, body.accepted)
    }

    @Test
    fun `sin posicion el registro sale sin lat ni lon`() {
        val obj = encode(IngestMapper.record(38L, row(eventID = 1, lat = null)))
        assertFalse(obj.containsKey("lat"))
        assertFalse(obj.containsKey("lon"))
    }

    @Test
    fun `antiguedad de la posicion en segundos con tope`() {
        assertEquals(0, IngestMapper.posAge(0))
        assertEquals(31, IngestMapper.posAge(31))
        assertEquals(255, IngestMapper.posAge(900))
        assertEquals(255, IngestMapper.posAge(null))
    }

    @Test
    fun `velocidad y redondeo`() {
        assertEquals(10, IngestMapper.speedKmh(2.78f))
        assertNull(IngestMapper.speedKmh(Float.NaN))
        assertEquals(-37.47555, IngestMapper.round5(-37.4755549), 0.0)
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
    fun `auth viaja en el campo auth`() {
        val obj = json.parseToJsonElement(
            json.encodeToString(com.rusertech.mobile.data.remote.api.AuthRequest.serializer(), com.rusertech.mobile.data.remote.api.AuthRequest("x"))
        ).jsonObject
        assertEquals("x", obj["auth"]!!.jsonPrimitive.content)
        assertFalse(obj.containsKey("cred"))
    }

    @Test
    fun `la foto viaja en photo en base64 y sin foto el campo no se envia`() {
        val photo = encode(IngestMapper.record(38L, row(eventID = IngestMapper.photoId("CARGO_START")), byteArrayOf(1, 2, 3)))
        assertEquals("16", photo["eventID"]!!.jsonPrimitive.content)
        assertEquals("AQID", photo["photo"]!!.jsonPrimitive.content)
        assertFalse(encode(IngestMapper.record(38L, row(eventID = 1))).containsKey("photo"))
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
