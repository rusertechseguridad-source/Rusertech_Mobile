package com.rusertech.mobile.data.remote

import com.rusertech.mobile.data.remote.api.ServerSession
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ServerSessionTest {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Test
    fun `credencial es base64 de fcmUser y codigo con el separador vigente`() {
        val fcm = "9b2f6a3e-4c1d-4e8a-9f7b-2d5c8e1a0b37"
        val code = "0e0a0b0c-1d2e-7f30-8a41-b52c63d74e85"
        val decoded = String(java.util.Base64.getDecoder().decode(ServerSession.credential(fcm, code)))
        assertEquals("$fcm:$code", decoded)
    }

    @Test
    fun `respuesta real del servidor del 08-12`() {
        val s = ServerSession.parse(json, """{"usuario":"9b2f6a3e-4c1d-4e8a-9f7b-2d5c8e1a0b37","nombre":"Nombre Apellido","tipo":"CH","rol":"Chofer","zh":"+00","token":"ey.x.y","expires_in":604800}""")!!
        assertEquals("ey.x.y", s.token)
        assertEquals("Nombre Apellido", s.name)
        assertEquals("", s.driverId)
        assertNull(s.photoBase64)
        assertEquals(ServerSession.PROFILE_TRUCK, s.profile)
    }

    @Test
    fun `respuesta en espanol con perfil de custodia`() {
        val s = ServerSession.parse(json, """{"nombre":"Pedro Lopez","id":12345,"foto":"AAAA","token":"ey.abc","perfil":"custodia"}""")!!
        assertEquals("ey.abc", s.token)
        assertEquals("Pedro Lopez", s.name)
        assertEquals("12345", s.driverId)
        assertEquals("AAAA", s.photoBase64)
        assertEquals(ServerSession.PROFILE_CUSTODY, s.profile)
    }

    @Test
    fun `sin perfil es camion y sin token no hay sesion`() {
        assertEquals(ServerSession.PROFILE_TRUCK, ServerSession.parse(json, """{"token":"t"}""")!!.profile)
        assertNull(ServerSession.parse(json, """{"nombre":"x"}"""))
        assertNull(ServerSession.parse(json, ""))
        assertNull(ServerSession.parse(json, "no es json"))
    }

    @Test
    fun `config parcial se lee`() {
        val s = ServerSession.parse(json, """{"token":"t","config":{"intervalIdleSeconds":15}}""")!!
        assertEquals(15, s.config?.intervalIdleSeconds)
    }

    @Test
    fun `assetID del 201 de activate`() {
        assertEquals("1234", ServerSession.parseAssetId(json, """{"assetID":1234}"""))
        assertEquals("AB-9", ServerSession.parseAssetId(json, """{"assetID":"AB-9"}"""))
        assertNull(ServerSession.parseAssetId(json, "{}"))
        assertNull(ServerSession.parseAssetId(json, ""))
        assertNull(ServerSession.parseAssetId(json, null))
        assertNull(ServerSession.parseAssetId(json, """{"assetID":null}"""))
        assertNull(ServerSession.parseAssetId(json, "<html></html>"))
    }
}
