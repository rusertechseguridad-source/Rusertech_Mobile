package com.rusertech.mobile.data.remote

import com.rusertech.mobile.data.remote.api.Routes
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RoutesTest {
    @Test
    fun `activate y auth van sin credencial, con o sin prefijo en la URL base`() {
        assertTrue(Routes.matches("/activate", Routes.NO_CREDENTIAL))
        assertTrue(Routes.matches("/auth/", Routes.NO_CREDENTIAL))
        assertTrue(Routes.matches("/api/auth", Routes.NO_CREDENTIAL))
        assertTrue(Routes.matches("/api/v1/mobile/login", Routes.NO_CREDENTIAL))
    }

    @Test
    fun `las demas rutas llevan Bearer`() {
        assertFalse(Routes.matches("/trip", Routes.NO_CREDENTIAL))
        assertFalse(Routes.matches("/point", Routes.NO_CREDENTIAL))
        assertFalse(Routes.matches("/authorize", Routes.NO_CREDENTIAL))
        assertFalse(Routes.matches("/oauth", Routes.NO_CREDENTIAL))
        assertFalse(Routes.matches("/trip/active", Routes.NO_CREDENTIAL))
        assertFalse(Routes.matches("/trip/x-auth/close", Routes.NO_CREDENTIAL))
    }

    /** Un 403 de estas rutas no corta el seguimiento; el de /ingest, sí. */
    @Test fun tripRoutes() {
        for (path in listOf("/trip", "/api/trip/", "/trip/active", "/trip/A-1/close")) assertTrue(path, Routes.isTrip(path))
        for (path in listOf("/ingest", "/auth", "/trips", "/trip/A1")) assertFalse(path, Routes.isTrip(path))
    }
}
