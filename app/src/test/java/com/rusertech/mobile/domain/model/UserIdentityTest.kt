package com.rusertech.mobile.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Credencial y guardia de seguimiento de 1.2.0 frente a la identidad 1.1.x. */
class UserIdentityTest {

    private fun legacy() = UserIdentity("12345678", "FFT540", "RUTA2648", "Rusertech_Mobile", "rtec_key")
    private fun device(auth: String?) = UserIdentity(
        documentId = "12345678", plate = if (auth != null) "FFT540" else "",
        avlUserCode = "Rusertech_Mobile", deviceActivated = true, authorizationId = auth
    )

    @Test fun `identidad 1_1_x sigue haciendo seguimiento con su key`() {
        val id = legacy()
        assertTrue(id.canTrack)
        assertTrue(id.canSync)
        assertEquals("rtec_key", id.apiKeyHeader)
    }

    @Test fun `telefono activado sin codigo no hace seguimiento pero la cola sube`() {
        val id = device(null)
        assertFalse(id.canTrack)
        assertTrue(id.canSync)
        assertNull(id.apiKeyHeader)
    }

    @Test fun `telefono activado con codigo hace seguimiento sin X-Hub-Api-Key`() {
        val id = device("0c8e5d2a-7b14-4e39-a6f1-3d92b8c47e05")
        assertTrue(id.canTrack)
        assertNull(id.apiKeyHeader)
    }
}
