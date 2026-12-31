package com.rusertech.mobile.data.remote

import com.rusertech.mobile.BuildConfig
import com.rusertech.mobile.data.local.prefs.UserPreferences
import com.rusertech.mobile.data.remote.api.AuthEventBus
import com.rusertech.mobile.data.remote.interceptor.AuthInterceptor
import com.rusertech.mobile.data.repository.DeviceRepository
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Qué corta el seguimiento y qué no, según la ruta que rechaza el servidor. */
@RunWith(RobolectricTestRunner::class)
class AuthInterceptorTest {
    private val bus = mockk<AuthEventBus>(relaxed = true)
    private val prefs = mockk<UserPreferences>(relaxed = true) { every { bearerToken() } returns "t" }
    private val device = mockk<DeviceRepository>(relaxed = true)

    private fun answer(path: String, code: Int) {
        val request = Request.Builder().url(BuildConfig.BACKEND_BASE_URL + path).build()
        val chain = mockk<Interceptor.Chain> {
            every { request() } returns request
            every { proceed(any()) } answers {
                Response.Builder().request(firstArg()).protocol(Protocol.HTTP_1_1).code(code).message("").build()
            }
        }
        AuthInterceptor(bus, prefs, CoroutineScope(Dispatchers.Unconfined)) { device }.intercept(chain)
    }

    @Test fun aPhoneRemovedByTheOperatorStops() {
        answer("ingest", 403)
        verify(exactly = 1) { bus.notifyAccessRevoked() }
    }

    /** Un 403 de un viaje no detiene nada: /auth confirma si es una baja. */
    @Test fun aRejectedTripOnlyAsksAuth() {
        for (path in listOf("trip", "trip/active", "trip/A1/close")) answer(path, 403)
        verify(exactly = 0) { bus.notifyAccessRevoked() }
        coVerify(exactly = 3) { device.authenticate("t") }
    }

    /** 401 ≠ 403: el seguimiento sigue y se pide otro token. */
    @Test fun anExpiredTokenIsRenewed() {
        answer("ingest", 401)
        verify(exactly = 0) { bus.notifyAccessRevoked() }
        coVerify(exactly = 1) { device.authenticate("t") }
    }
}
