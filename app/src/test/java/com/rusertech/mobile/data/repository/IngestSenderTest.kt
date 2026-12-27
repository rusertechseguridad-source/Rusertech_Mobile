package com.rusertech.mobile.data.repository

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.rusertech.mobile.data.local.db.AppDatabase
import com.rusertech.mobile.data.local.db.AttachmentEntity
import com.rusertech.mobile.data.local.db.EventEntity
import com.rusertech.mobile.data.local.db.LocationEntity
import com.rusertech.mobile.data.local.prefs.UserPreferences
import com.rusertech.mobile.data.remote.api.IngestPoint
import com.rusertech.mobile.data.remote.api.IngestResponse
import com.rusertech.mobile.data.remote.api.TrackingApi
import com.rusertech.mobile.util.NetworkUtil
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import retrofit2.Response
import java.io.File
import java.io.IOException

/** Envío de lo pendiente: nada se da por entregado sin un 200 del servidor. */
@RunWith(RobolectricTestRunner::class)
class IngestSenderTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private lateinit var db: AppDatabase
    private lateinit var scope: CoroutineScope
    private val api = mockk<TrackingApi>()
    private val prefs = mockk<UserPreferences>(relaxed = true)
    private val network = mockk<NetworkUtil>()
    private val requests = mutableListOf<List<IngestPoint>>()
    private lateinit var sender: IngestSender

    /** Respuesta del servidor simulado para cada pedido. */
    private var server: suspend (List<IngestPoint>) -> Response<IngestResponse> = { ok(it.size) }

    @Before fun setup() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        // El Android simulado no tiene Process.getStartElapsedRealtime().
        mockkObject(DeliveryNotes)
        coEvery { DeliveryNotes.onDelivered(any(), any()) } returns Unit
        coEvery { prefs.assetId() } returns "1"
        coEvery { prefs.authorizationSnapshot() } returns null
        every { network.isOnline() } returns false
        coEvery { api.ingestPoints(any()) } coAnswers {
            val batch = firstArg<List<IngestPoint>>()
            synchronized(requests) { requests += batch }
            server(batch)
        }
        sender = IngestSender(context, db.locationDao(), db.eventDao(), db.attachmentDao(), api, prefs, network, scope)
    }

    @After fun teardown() {
        unmockkObject(DeliveryNotes)
        scope.cancel()
        db.close()
    }

    private fun ok(n: Int) = Response.success(IngestResponse(n))
    private fun error(code: Int): Response<IngestResponse> = Response.error(code, "".toResponseBody(null))

    private val t0 = System.currentTimeMillis() - 60_000L

    private suspend fun point(at: Long = t0, speed: Float = 10f) = db.locationDao().insert(
        LocationEntity(latitude = -34.6, longitude = -58.4, accuracy = 5f, speed = speed, heading = 90f,
            altitude = 0.0, battery = 80, timestamp = at)
    )

    private suspend fun event(type: String = "MOB_SOS", at: Long = t0): EventEntity {
        val e = EventEntity(type = type, latitude = -34.6, longitude = -58.4, timestamp = at)
        return e.copy(id = db.eventDao().insert(e))
    }

    @Test fun eventsAndPointsGoInOneBatchByTime() = runBlocking {
        point(t0 + 2_000); event("MOB_CHKPT", t0 + 1_000); point(t0)
        assertEquals(3, sender.sendAll())
        assertEquals(1, requests.size)
        assertEquals(listOf(0, 3, 0), requests[0].map { it.eventID })
        assertTrue(db.locationDao().getUnsynced().isEmpty())
        assertTrue(db.eventDao().getUnsynced().isEmpty())
    }

    @Test fun nothingIsMarkedWithoutA200() = runBlocking {
        point(); event()
        server = { error(500) }
        try { sender.sendAll(); fail("tenía que fallar") } catch (_: IllegalStateException) {}
        server = { throw IOException("sin conexión") }
        try { sender.sendAll(); fail("tenía que fallar") } catch (_: IOException) {}
        assertEquals(1, db.locationDao().getUnsynced().size)
        assertEquals(1, db.eventDao().getUnsynced().size)
    }

    @Test fun anInvalidRecordDoesNotBlockTheSos() = runBlocking {
        point(); event()
        server = { batch -> if (batch.any { it.eventID == 0 }) error(400) else ok(batch.size) }
        try { sender.sendAll(); fail("tenía que avisar los rechazados") } catch (_: IllegalStateException) {}
        assertTrue(db.eventDao().getUnsynced().isEmpty())
        assertEquals(1, db.locationDao().getUnsynced().size)
        // En cuarentena: el próximo ciclo no lo vuelve a mandar.
        requests.clear()
        assertEquals(0, sender.sendAll())
        assertTrue(requests.isEmpty())
    }

    /** Cinco fotos que fallan no le sacan el lugar a la sexta. */
    @Test fun waitingPhotosDoNotBlockTheNextOne() = runBlocking {
        val dir = File(context.filesDir, "cargo_photos").apply { mkdirs() }
        repeat(6) { i ->
            val f = File(dir, "p$i.jpg").apply { writeBytes(byteArrayOf(i.toByte())) }
            db.attachmentDao().insert(AttachmentEntity(localPath = f.absolutePath, type = "other",
                latitude = -34.6, longitude = -58.4, timestamp = t0 + i * 1_000L))
        }
        server = { error(413) }
        assertEquals(0, sender.sendAll())
        assertEquals(5, requests.size)
        server = { ok(it.size) }
        assertEquals(1, sender.sendAll())
    }

    /** Un SOS viejo sale primero aunque el servidor rechace toda la cola de puntos. */
    @Test fun sosIsNotBlockedByRejectedPoints() = runBlocking {
        for (code in listOf(400, 413, 500)) {
            requests.clear()
            repeat(60) { point(t0 + it * 100L) }
            event(at = t0 + 30_000L)
            server = { batch -> if (batch.any { it.eventID == 0 }) error(code) else ok(batch.size) }
            try { sender.sendAll() } catch (_: IllegalStateException) {}
            assertEquals("con $code", 1, requests[0].single().eventID)
            assertTrue("con $code", db.eventDao().getUnsynced().isEmpty())
        }
    }

    /** Un SOS que el servidor no puede guardar no deja sin salida al resto. */
    @Test fun failingSosDoesNotBlockTheRest() = runBlocking {
        event(); point()
        server = { batch -> if (batch.any { it.eventID == 1 }) error(500) else ok(batch.size) }
        try { sender.sendAll(); fail("tenía que avisar") } catch (_: IllegalStateException) {}
        assertTrue(db.locationDao().getUnsynced().isEmpty())
        assertEquals("el SOS queda", 1, db.eventDao().getUnsynced().size)
    }

    /** Un solo registro inválido en una cola larga: sale todo menos ese. */
    @Test fun oneBadRecordIsIsolated() = runBlocking {
        for (code in listOf(400, 500)) {
            requests.clear()
            repeat(300) { point(t0 + it * 1_000L, speed = if (it == 211) 99f else 10f) }
            server = { batch -> if (batch.any { it.speed == 356 }) error(code) else ok(batch.size) }
            try { sender.sendAll(); fail("tenía que avisar") } catch (_: IllegalStateException) {}
            assertTrue("con $code", db.locationDao().getUnsynced(500).all { it.speed == 99f })
            assertTrue("pedidos: ${requests.size}", requests.size < 25)
        }
    }

    /** Servidor caído: no se gastan datos partiendo la cola. */
    @Test fun serverDownIsNotSplit() = runBlocking {
        repeat(100) { point(t0 + it) }
        server = { error(503) }
        try { sender.sendAll(); fail("tenía que avisar") } catch (_: IllegalStateException) {}
        assertEquals(1, requests.size)
        assertEquals(100, db.locationDao().getUnsynced(500).size)
    }

    /** Una foto lenta no frena a las posiciones ni a los SOS. */
    @Test fun slowPhotoDoesNotBlockLightSending() = runBlocking {
        val f = File(context.filesDir, "cargo_photos/lenta.jpg").apply { parentFile!!.mkdirs(); writeBytes(byteArrayOf(1)) }
        db.attachmentDao().insert(AttachmentEntity(localPath = f.absolutePath, type = "other",
            latitude = -34.6, longitude = -58.4, timestamp = t0))
        val uploading = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        server = { batch ->
            if (batch.any { it.photo != null }) { uploading.complete(Unit); release.await() }
            ok(batch.size)
        }
        val slow = async(Dispatchers.IO) { sender.sendAll() }
        uploading.await()
        event(); point()
        assertEquals(2, sender.sendAll())
        release.complete(Unit)
        assertEquals(1, slow.await())
    }

    @Test fun accessRevokedStopsTheCycle() = runBlocking {
        point()
        server = { error(403) }
        try { sender.sendAll(); fail("tenía que cortar") } catch (_: EventRepository.AccessRevokedException) {}
        assertEquals(1, db.locationDao().getUnsynced().size)
    }

    /** El SOS sale por el envío urgente mientras corre un lote: una sola vez. */
    @Test fun sosInFlightIsNotSentTwice() = runBlocking {
        val sos = event()
        point()
        val arrived = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        server = { batch ->
            if (batch.singleOrNull()?.eventID == 1) { arrived.complete(Unit); release.await() }
            ok(batch.size)
        }
        val urgent = async(Dispatchers.IO) { sender.sendEventUrgent(sos) }
        arrived.await()
        sender.sendAll()
        release.complete(Unit)
        assertTrue(urgent.await())
        sender.sendAll()
        assertEquals(1, requests.flatten().count { it.eventID == 1 })
    }

    /** El evento leído antes de que el urgente termine no se reenvía después. */
    @Test fun sosAlreadyDeliveredIsNotSentAgain() = runBlocking {
        val sos = event()
        assertTrue(sender.sendEventUrgent(sos))
        assertTrue("ya entregado", sender.sendEventUrgent(sos))
        assertEquals(1, requests.flatten().count { it.eventID == 1 })
    }

    @Test fun eventTakesSpeedFromTheNearestFix() = runBlocking {
        point(t0, speed = 20f); event(at = t0 + 5_000)
        sender.sendAll()
        assertEquals(72, requests.flatten().first { it.eventID == 1 }.speed)
    }

    @Test fun photoGoesAloneAndItsFileIsDeletedOnlyWithA200() = runBlocking {
        val file = File(context.filesDir, "cargo_photos/f.jpg").apply { parentFile!!.mkdirs(); writeBytes(byteArrayOf(1, 2, 3)) }
        db.attachmentDao().insert(AttachmentEntity(localPath = file.absolutePath, type = "cargo_start",
            latitude = -34.6, longitude = -58.4, timestamp = t0, authorizationId = "A"))
        coEvery { prefs.authorizationSnapshot() } returns mockk(relaxed = true) { every { id } returns "A" }
        point()
        server = { batch -> if (batch.any { it.photo != null }) ok(0) else ok(batch.size) }
        sender.sendAll()
        assertTrue("el servidor no la tomó: el archivo sigue", file.exists())
        assertEquals(2, requests.size)
        assertEquals(null, requests[0].single().photo)

        // Otra instancia: sin la espera de la foto que falló.
        sender = IngestSender(context, db.locationDao(), db.eventDao(), db.attachmentDao(), api, prefs, network, scope)
        server = { ok(it.size) }
        assertEquals(1, sender.sendAll())
        assertFalse(file.exists())
        assertTrue(db.attachmentDao().getUnuploaded().isEmpty())
    }
}
