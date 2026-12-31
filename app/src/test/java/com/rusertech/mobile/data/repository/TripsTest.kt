package com.rusertech.mobile.data.repository

import com.rusertech.mobile.data.local.prefs.ActiveTrip
import com.rusertech.mobile.data.local.prefs.LocalAuthorization
import com.rusertech.mobile.data.local.prefs.UserPreferences
import com.rusertech.mobile.data.remote.api.PendingTrip
import com.rusertech.mobile.data.remote.api.TripAuthorizationApi
import com.rusertech.mobile.data.repository.DeviceRepository.StartResult
import com.rusertech.mobile.data.repository.DeviceRepository.TripsResult
import com.rusertech.mobile.util.NetworkUtil
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import retrofit2.Response
import java.io.IOException

/** Bandeja de viajes: qué se ofrece, qué se abre y qué no cierra un viaje en curso. */
@RunWith(RobolectricTestRunner::class)
class TripsTest {
    private val api = mockk<TripAuthorizationApi>()
    private val prefs = mockk<UserPreferences>(relaxed = true)
    private val network = mockk<NetworkUtil>()
    private val activeTrip = MutableStateFlow<ActiveTrip?>(null)
    private var open: LocalAuthorization? = null
    private val repo = DeviceRepository(
        mockk(relaxed = true), prefs, mockk(relaxed = true), api, mockk(relaxed = true), mockk(relaxed = true),
        mockk(relaxed = true), network, com.rusertech.mobile.di.NetworkModule.provideJson(), mockk(relaxed = true),
        mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true)
    )
    private val trip = PendingTrip("77", enabled = true, plate = "AB123CD", origin = "Rosario", destination = "Salta")

    @Before fun setup() {
        every { network.isOnline() } returns true
        every { prefs.activeTrip } returns activeTrip
        every { prefs.driverProfile } returns MutableStateFlow("truck")
        coEvery { prefs.isDeviceActivated() } returns true
        coEvery { prefs.pendingAuthCloseSnapshot() } returns null
        coEvery { api.active() } returns text("null")
        coEvery { prefs.authorizationSnapshot() } answers { open }
        coEvery { prefs.setAuthorization(any()) } answers { open = firstArg() }
        coEvery { prefs.setActiveTrip(any()) } answers { activeTrip.value = firstArg() }
        coEvery { prefs.clearActiveTrip() } answers { activeTrip.value = null }
    }

    private fun text(body: String): Response<ResponseBody> = Response.success(body.toResponseBody(null))

    @Test fun theListTellsApartEmptyMissingAndOffline() = runBlocking {
        coEvery { api.trips() } returns text("[]")
        assertEquals(TripsResult.Loaded(emptyList()), repo.pendingTrips())
        coEvery { api.trips() } returns text("")
        assertEquals(TripsResult.Unavailable, repo.pendingTrips())
        coEvery { api.trips() } returns Response.error(404, "".toResponseBody(null))
        assertEquals(TripsResult.Unavailable, repo.pendingTrips())
        coEvery { api.trips() } returns Response.error(401, "".toResponseBody(null))
        assertEquals(TripsResult.NotRecognized, repo.pendingTrips())
        coEvery { api.trips() } throws IOException()
        assertEquals(TripsResult.Offline, repo.pendingTrips())
    }

    @Test fun startingATripKeepsItsRoute() = runBlocking {
        coEvery { api.start(any()) } returns text("""{"authorizationID":"A1","operationType":"trip","tripID":"77"}""")
        assertEquals(StartResult.Started, repo.startTrip(trip))
        assertEquals("A1", open!!.id)
        assertEquals("Rosario" to "Salta", activeTrip.value!!.let { it.origin to it.destination })
        assertEquals("77", activeTrip.value!!.tripId)
        assertTrue(repo.hasOpenTrip())
    }

    /** El servidor ya lo abrió: números, nulls o una config rota no pueden dejarlo sin seguimiento. */
    @Test fun aLooseAnswerStillStartsTheTrip() = runBlocking {
        coEvery { api.start(any()) } returns text("""{"authorizationID":987,"tripID":77,"plate":null,"profile":null,"config":{"stopThresholdMinutes":"x"}}""")
        assertEquals(StartResult.Started, repo.startTrip(trip))
        assertEquals("987" to "77", open!!.let { it.id to it.tripId })
    }

    /** La respuesta no repite el tipo: vale el de la bandeja. */
    @Test fun aFreeTripStaysFree() = runBlocking {
        coEvery { api.start(any()) } returns text("""{"authorizationID":"A1","tripID":"77"}""")
        assertEquals(StartResult.Started, repo.startTrip(trip.copy(isFree = true)))
        assertTrue(open!!.isFree)
        assertEquals(null, activeTrip.value)
    }

    /** Se cortó la señal justo después de iniciar: el servidor dice que quedó abierto. */
    @Test fun aLostAnswerIsRecovered() = runBlocking {
        coEvery { api.start(any()) } throws IOException()
        coEvery { api.active() } returns text("""{"authorizationID":"A1","tripID":"77"}""")
        assertEquals(StartResult.Started, repo.startTrip(trip))
        assertEquals("Rosario", activeTrip.value!!.origin)
        // Y si el que quedó abierto es otro, se avisa cuál.
        open = null
        coEvery { api.active() } returns text("""{"authorizationID":"A2","tripID":"78"}""")
        assertEquals(StartResult.OtherOpen("78"), repo.startTrip(trip))
    }

    /** Un id que no entra en la ruta de cierre no se guarda: no se podría cerrar nunca. */
    @Test fun anUnusableIdOpensNothing() = runBlocking {
        for (id in listOf("", "..", "a/b")) {
            coEvery { api.start(any()) } returns text("""{"authorizationID":"$id","tripID":"77"}""")
            assertTrue(repo.startTrip(trip) is StartResult.Failed)
            assertEquals(null, open)
        }
    }

    /** Un texto técnico del servidor no llega a la pantalla. */
    @Test fun technicalErrorsAreNotShown() = runBlocking {
        val sql = "x".repeat(161)
        coEvery { api.start(any()) } returns Response.error(409, """{"message":"$sql"}""".toResponseBody(null))
        assertTrue((repo.startTrip(trip) as StartResult.Failed).message.startsWith("Este viaje ya no está disponible"))
    }

    /** Sin respuesta del servidor no se da por verificado: la bandeja vuelve a preguntar. */
    @Test fun theOpenTripCheckSaysIfItWasAnswered() = runBlocking {
        assertTrue(repo.reconcileOnStart())
        coEvery { api.active() } returns text("")
        assertEquals(false, repo.reconcileOnStart())
        coEvery { api.active() } throws IOException()
        assertEquals(false, repo.reconcileOnStart())
    }

    @Test fun aRefusedTripOpensNothing() = runBlocking {
        coEvery { api.start(any()) } returns Response.error(409, """{"error":"x","message":"Lo tomó otro teléfono"}""".toResponseBody(null))
        assertEquals(StartResult.Failed("Lo tomó otro teléfono"), repo.startTrip(trip))
        assertEquals(null, open)
        assertEquals(null, activeTrip.value)
    }

    /** Sin confirmar el cierre del anterior no se abre otro. */
    @Test fun aPendingCloseGoesFirst() = runBlocking {
        coEvery { prefs.pendingAuthCloseSnapshot() } returns ("A0" to 1L)
        coEvery { api.close(any(), any()) } returns Response.error(500, "".toResponseBody(null))
        assertTrue(repo.startTrip(trip) is StartResult.Failed)
        coVerify(exactly = 0) { api.start(any()) }
    }

    /** Vale el código HTTP: un cierre aceptado sin cuerpo no traba el viaje siguiente. */
    @Test fun aCloseIsConfirmedByItsCode() = runBlocking {
        coEvery { prefs.pendingAuthCloseSnapshot() } returns ("A0" to 1L)
        coEvery { api.close(any(), any()) } returns text("")
        assertTrue(repo.retryPendingAuthClose())
        // 404 vacío: puede faltar el método. Si ya respondió la bandeja, es que no existe el viaje.
        coEvery { api.close(any(), any()) } returns Response.error(404, "".toResponseBody(null))
        assertEquals(false, repo.retryPendingAuthClose())
        coEvery { api.trips() } returns text("[]")
        repo.pendingTrips()
        assertTrue(repo.retryPendingAuthClose())
        coVerify(exactly = 2) { prefs.clearPendingAuthClose("A0") }
    }

    /** Solo el literal `null` cierra el viaje; ni un cuerpo vacío ni el seguimiento de prueba. */
    @Test fun onlyAnExplicitNullClosesTheTrip() = runBlocking {
        open = LocalAuthorization("A1", "", "free", "truck", null)
        coEvery { api.active() } returns text("")
        repo.reconcileOnStart()
        assertEquals("A1", open?.id)
        coEvery { api.active() } returns text("null")
        repo.reconcileOnStart()
        assertEquals(null, open)

        repo.startLocalTest()
        repo.reconcileOnStart()
        assertTrue(open!!.isFree)
        assertTrue(repo.hasOpenTrip())
    }
}
