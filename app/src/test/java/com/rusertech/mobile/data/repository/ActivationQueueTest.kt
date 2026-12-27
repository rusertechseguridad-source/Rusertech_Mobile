package com.rusertech.mobile.data.repository

import com.rusertech.mobile.data.local.prefs.UserPreferences
import com.rusertech.mobile.data.remote.api.ActivationApi
import com.rusertech.mobile.util.NetworkUtil
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import retrofit2.Response
import java.io.IOException

/** Al activar, la cola se separa antes de guardar el código y de pedir la sesión. */
@RunWith(RobolectricTestRunner::class)
class ActivationQueueTest {
    private val prefs = mockk<UserPreferences>(relaxed = true)
    private val api = mockk<ActivationApi>()
    private val sender = mockk<IngestSender>(relaxed = true)
    private val network = mockk<NetworkUtil> { every { isOnline() } returns true }
    private val repository = DeviceRepository(
        androidx.test.core.app.ApplicationProvider.getApplicationContext(), prefs, api, mockk(), mockk(relaxed = true),
        mockk(), mockk(), network, Json, mockk(), mockk(), mockk(), mockk(), sender
    )

    init {
        coEvery { api.activate(any()) } returns Response.success("""{"assetID": 77}""".toResponseBody(null))
        coEvery { api.auth(any()) } throws IOException("sin señal")
        coEvery { prefs.assetId() } returns "77"
    }

    @Test fun theQueueIsSeparatedBeforeAnythingElse() = runBlocking {
        repository.activate("codigo", byteArrayOf(1))
        coVerifyOrder {
            prefs.saveAssetId("77")
            sender.claimQueue(77)
            prefs.saveActivationId("codigo")
            api.auth(any())
        }
    }

    /** Si no se puede separar, no queda activado: se vuelve a tocar ACTIVAR. */
    @Test fun withoutSeparatingTheQueueItDoesNotActivate() = runBlocking {
        coEvery { sender.claimQueue(any()) } throws IOException("sin espacio")
        assertTrue(repository.activate("codigo", byteArrayOf(1)) is DeviceRepository.ActivateResult.Failed)
        coEvery { prefs.assetId() } returns null
        coEvery { prefs.hasAssetId() } returns true
        assertTrue(repository.activate("codigo", byteArrayOf(1)) is DeviceRepository.ActivateResult.Failed)
        coVerify(exactly = 0) { prefs.saveActivationId(any()) }
    }
}
