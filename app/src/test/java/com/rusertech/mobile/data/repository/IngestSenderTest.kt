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
import kotlinx.coroutines.flow.first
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
    private lateinit var store: RecordStore
    private fun newSender() = IngestSender(context, store, db.queueDao(), db.locationDao(), db.attachmentDao(), api, prefs, network, scope)

    /** Respuesta del servidor simulado para cada pedido. */
    private var server: suspend (List<IngestPoint>) -> Response<IngestResponse> = { ok(it.size) }

    @Before fun setup() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        store = RecordStore(db)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        // El Android simulado no tiene Process.getStartElapsedRealtime().
        mockkObject(DeliveryNotes)
        coEvery { DeliveryNotes.onDelivered(any(), any(), any()) } returns Unit
        coEvery { prefs.assetId() } returns "1"
        coEvery { prefs.isDeviceActivated() } returns true
        coEvery { prefs.authorizationSnapshot() } returns null
        every { network.isOnline() } returns false
        coEvery { api.ingestPoints(any()) } coAnswers {
            val batch = firstArg<List<IngestPoint>>()
            synchronized(requests) { requests += batch }
            server(batch)
        }
        sender = newSender()
    }

    @After fun teardown() {
        unmockkObject(DeliveryNotes)
        scope.cancel()
        db.close()
    }

    private fun ok(n: Int) = Response.success(IngestResponse(n))
    private fun error(code: Int): Response<IngestResponse> = Response.error(code, "".toResponseBody(null))

    private val t0 = System.currentTimeMillis() - 60_000L

    private suspend fun point(at: Long = t0, speed: Float = 10f, auth: String? = null) = store.saveLocation(
        LocationEntity(latitude = -34.6, longitude = -58.4, accuracy = 5f, speed = speed, heading = 90f,
            altitude = 0.0, battery = 80, timestamp = at, authorizationId = auth)
    )

    private suspend fun event(type: String = "MOB_SOS", at: Long = t0, noPosition: Boolean = false): EventEntity =
        store.saveEvent(EventEntity(type = type, latitude = if (noPosition) 0.0 else -34.6,
            longitude = if (noPosition) 0.0 else -58.4, timestamp = at, awaitingFix = noPosition), 0, 80)

    private suspend fun photo(at: Long = t0, auth: String? = null, lat: Double? = -34.6) = store.savePhoto(
        AttachmentEntity(localPath = "", type = "OTHER", latitude = lat ?: 0.0, longitude = -58.4, timestamp = at, authorizationId = auth),
        lat, lat?.let { -58.4 }, 0, 80, byteArrayOf(1, 2, 3))

    private suspend fun queued() = db.queueDao().count()

    @Test fun eventsAndPointsGoInOneBatchByTime() = runBlocking {
        point(t0 + 2_000); event("MOB_CHKPT", t0 + 1_000); point(t0)
        assertEquals(3, sender.sendAll())
        assertEquals(1, requests.size)
        assertEquals(listOf(1, 103, 1), requests[0].map { it.eventID })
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
        server = { batch -> if (batch.any { it.eventID == 1 }) error(400) else ok(batch.size) }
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
        repeat(6) { photo(t0 + it * 1_000L) }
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
            server = { batch -> if (batch.any { it.eventID == 1 }) error(code) else ok(batch.size) }
            try { sender.sendAll() } catch (_: IllegalStateException) {}
            assertEquals("con $code", 2, requests[0].single().eventID)
            assertTrue("con $code", db.eventDao().getUnsynced().isEmpty())
        }
    }

    /** Un SOS que el servidor no puede guardar no deja sin salida al resto. */
    @Test fun failingSosDoesNotBlockTheRest() = runBlocking {
        event(); point()
        server = { batch -> if (batch.any { it.eventID == 2 }) error(500) else ok(batch.size) }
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
        photo()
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
            if (batch.singleOrNull()?.eventID == 2) { arrived.complete(Unit); release.await() }
            ok(batch.size)
        }
        val urgent = async(Dispatchers.IO) { sender.sendUrgent(sos.queueId!!) }
        arrived.await()
        sender.sendAll()
        release.complete(Unit)
        assertTrue(urgent.await())
        sender.sendAll()
        assertEquals(1, requests.flatten().count { it.eventID == 2 })
    }

    /** El evento leído antes de que el urgente termine no se reenvía después. */
    @Test fun sosAlreadyDeliveredIsNotSentAgain() = runBlocking {
        val sos = event()
        assertTrue(sender.sendUrgent(sos.queueId!!))
        assertTrue("ya entregado", sender.sendUrgent(sos.queueId!!))
        assertEquals(1, requests.flatten().count { it.eventID == 2 })
    }

    @Test fun eventTakesSpeedFromTheNearestFix() = runBlocking {
        point(t0, speed = 20f); event(at = t0 + 5_000)
        sender.sendAll()
        assertEquals(72, requests.flatten().first { it.eventID == 2 }.speed)
    }

    @Test fun photoGoesAloneAndIsDeletedOnlyWhenTaken() = runBlocking {
        photo(auth = "A")
        coEvery { prefs.authorizationSnapshot() } returns mockk(relaxed = true) { every { id } returns "A" }
        point(auth = "A")
        server = { batch -> if (batch.any { it.photo != null }) error(500) else ok(batch.size) }
        sender.sendAll()
        assertEquals("el servidor no la tomó: la foto sigue", 1, queued())
        assertEquals(2, requests.size)
        assertEquals(null, requests[0].single().photo)

        // Otra instancia: sin la espera de la foto que falló.
        sender = newSender()
        server = { ok(it.size) }
        assertEquals(1, sender.sendAll())
        assertEquals("AQID", requests.last().single().photo)
        assertEquals(0, queued())
        assertTrue("queda en el historial como subida", db.attachmentDao().getRecent().first().single().isUploaded)
    }

    /** Con el 200 se vacía la cola, pero el mapa y las métricas conservan todo. */
    @Test fun historyStaysAfterA200() = runBlocking {
        coEvery { prefs.authorizationSnapshot() } returns mockk(relaxed = true) { every { id } returns "A" }
        point(auth = "A"); point(t0 + 1, auth = "A")
        sender.sendAll()
        assertEquals(0, queued())
        assertEquals(2, db.locationDao().getTrackSince(0).size)
        assertTrue(db.locationDao().getUnsynced().isEmpty())
    }

    /** Un SOS sin ninguna posición sale igual, sin lat ni lon. */
    @Test fun sosWithoutPositionIsSent() = runBlocking {
        event(noPosition = true)
        assertEquals(1, sender.sendAll())
        assertEquals(null, requests.single().single().lat)
    }

    /** Si el servidor no toma registros sin posición, no frenan ni se pierden. */
    @Test fun rejectedRecordsWithoutPositionDoNotBlock() = runBlocking {
        repeat(100) { store.savePresenceWithoutPosition(t0 + it * 30_000L, 80) }
        val sos = event(noPosition = true)
        point()
        server = { batch -> if (batch.any { it.lat == null }) error(400) else ok(batch.size) }
        try { sender.sendAll(); fail("tenía que avisar") } catch (_: IllegalStateException) {}
        assertTrue(db.locationDao().getUnsynced().isEmpty())
        assertEquals(101, queued())
        assertTrue("pedidos: ${requests.size}", requests.size <= 3)

        // Llega una posición: el SOS se completa y sale sin esperar.
        sender.retryNow(store.resolveAwaitingFix(-34.7, -58.5))
        requests.clear()
        sender.sendAll()
        assertEquals(-34.7, requests.single().single().lat!!, 0.0)
        assertTrue(sender.sendUrgent(sos.queueId!!))
        assertEquals(100, queued())
    }

    /** Después de una falla se prueba con un lote chico; con el 200 vuelve el normal. */
    @Test fun afterAFailureASmallBatchGoesFirst() = runBlocking {
        repeat(200) { point(t0 + it) }
        server = { throw IOException("sin conexión") }
        try { sender.sendAll(); fail("tenía que fallar") } catch (_: IOException) {}
        assertEquals(200, requests.single().size)
        // En pausa: no se reenvía enseguida.
        try { sender.sendAll(); fail("en pausa") } catch (_: IllegalStateException) {}
        assertEquals(1, requests.size)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(16))
        server = { ok(it.size) }
        requests.clear()
        assertEquals(200, sender.sendAll())
        assertEquals(listOf(25, 175), requests.map { it.size })
    }

    /** Lo guardado sin red sale solo cuando vuelve, sin que nadie lo pida. */
    @Test fun queueDrainsByItselfWhenTheNetworkReturns() = runBlocking {
        point(); sender.requestSend()
        kotlinx.coroutines.delay(300)
        assertEquals(1, queued())
        every { network.isOnline() } returns true
        kotlinx.coroutines.withTimeout(IngestSender.CHECK_EVERY_MS * 2) {
            while (queued() > 0) kotlinx.coroutines.delay(50)
        }
        assertEquals(1, requests.size)
    }

    /** Dos ciclos a la vez no encolan dos veces la misma foto. */
    @Test fun oldPhotoIsQueuedOnce() = runBlocking {
        val row = AttachmentEntity(localPath = "/x.jpg", type = "OTHER", latitude = 0.0, longitude = 0.0, timestamp = t0)
        val saved = row.copy(id = db.attachmentDao().insert(row))
        store.queueOldPhoto(saved, byteArrayOf(1)); store.queueOldPhoto(saved, byteArrayOf(1))
        assertEquals(1, queued())
    }

    /** Una foto de una versión anterior, en archivo, pasa a la cola y sale. */
    @Test fun oldPhotoFileIsAdopted() = runBlocking {
        scope.cancel()
        val file = File(context.filesDir, "cargo_photos/vieja.jpg").apply { parentFile!!.mkdirs(); writeBytes(byteArrayOf(1, 2, 3)) }
        db.attachmentDao().insert(AttachmentEntity(localPath = file.absolutePath, type = "CARGO_END", latitude = -34.6, longitude = -58.4, timestamp = t0))
        db.attachmentDao().insert(AttachmentEntity(localPath = "/no/existe.jpg", type = "OTHER", latitude = 0.0, longitude = 0.0, timestamp = t0))
        sender = newSender()
        assertEquals(1, sender.sendAll())
        assertEquals(117, requests.single().single().eventID)
        assertEquals("la que no tiene archivo se descarta", 0, db.attachmentDao().getPendingCount().first())
    }

    private fun later(seconds: Long) =
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(seconds))

    /** Diez registros viejos que el servidor nunca toma no traban la cola. */
    @Test fun oldBadRecordsDoNotBlockTheNewOnes() = runBlocking {
        for (code in listOf(400, 422, 500, 413)) {
            sender = newSender()
            db.clearAllTables()
            repeat(10) { point(t0 - 100_000L + it, speed = 99f) }
            repeat(40) { point(t0 + it) }
            server = { batch -> if (batch.any { it.speed == 356 }) error(code) else ok(batch.size) }
            repeat(4) { try { sender.sendAll() } catch (_: IllegalStateException) {}; later(16) }
            val left = db.locationDao().getUnsynced(500)
            assertTrue("con $code quedan ${left.size}", left.all { it.speed == 99f })
        }
    }

    /** Con un error del servidor y poco pendiente también se espera. */
    @Test fun aServerErrorPausesEvenWithFewRecords() = runBlocking {
        point()
        for (code in listOf(500, 422)) {
            sender = newSender()
            server = { error(code) }
            try { sender.sendAll(); fail("tenía que avisar") } catch (_: IllegalStateException) {}
            requests.clear()
            try { sender.sendAll() } catch (_: IllegalStateException) {}
            assertTrue("con $code insistió", requests.isEmpty())
        }
    }

    /** `accepted: 0` es un repetido que el servidor ya tiene: con el 200 sale de la cola. */
    @Test fun aRepeatedRecordIsDelivered() = runBlocking {
        val sos = event(); point(); photo()
        server = { ok(0) }
        assertTrue(sender.sendUrgent(sos.queueId!!))
        sender.sendAll()
        assertEquals(0, queued())
        assertEquals(0, db.eventDao().getUnsynced().size)
        assertTrue(db.attachmentDao().getRecent().first().single().isUploaded)
    }

    /** El 200 entrega el lote entero, con repetidos adentro o sin `accepted`. */
    @Test fun a200DeliversTheWholeBatch() = runBlocking {
        scope.cancel()
        for (body in listOf(IngestResponse(1), IngestResponse(null))) {
            sender = newSender()
            point(t0); point(t0 + 30_000)
            server = { Response.success(body) }
            assertEquals(2, sender.sendAll())
            assertEquals(0, queued())
        }
    }

    /** Un 200 que no es del servidor (no se puede leer) no borra ni el SOS ni la foto. */
    @Test fun anUnreadable200KeepsEverything() = runBlocking {
        val sos = event(); photo()
        server = { throw kotlinx.serialization.SerializationException("<html>") }
        assertEquals(false, sender.sendUrgent(sos.queueId!!))
        try { sender.sendAll() } catch (_: IllegalStateException) {}
        assertEquals(2, queued())
    }

    /** Dado de baja no sale nada, aunque quede un assetID guardado. */
    @Test fun nothingIsSentWithoutASession() = runBlocking {
        val sos = event(); photo()
        coEvery { prefs.isDeviceActivated() } returns false
        sender.sendAll()
        assertEquals(false, sender.sendUrgent(sos.queueId!!))
        assertTrue(requests.isEmpty())
        assertEquals(2, queued())
    }

    /** Un SOS sin ubicación lo está hasta que haya una posición posterior. */
    @Test fun sosWithoutPositionStateFollowsTheQueue() = runBlocking {
        val dao = db.eventDao()
        point(t0 - 3_600_000L)
        assertEquals(null, dao.sosWithoutPosition())
        val sos = event(noPosition = true)
        assertEquals("sin enviar", 0, dao.sosWithoutPosition())
        sender.sendUrgent(sos.queueId!!)
        assertEquals("salió sin ubicación", 1, dao.sosWithoutPosition())
        // Uno que ya salió no se completa: es lo que tiene el servidor.
        assertTrue(store.resolveAwaitingFix(-34.7, -58.5).isEmpty())
        point(t0 + 30_000L)
        assertEquals("guardada pero sin enviar", 1, dao.sosWithoutPosition())
        sender.sendAll()
        assertEquals(null, dao.sosWithoutPosition())
        // Cierra el viaje con un latido como último registro: no reaparece.
        store.saveLocation(LocationEntity(latitude = -34.6, longitude = -58.4, accuracy = 5f, speed = 0f, heading = 0f,
            altitude = 0.0, battery = 80, timestamp = t0 + 40_000L, isHeartbeat = true))
        sender.sendAll()
        store.purge(null, System.currentTimeMillis())
        assertEquals(null, dao.sosWithoutPosition())
    }

    /** Malos adelante y también el último: igual salen los buenos del medio. */
    @Test fun goodRecordsBetweenBadOnesGoOut() = runBlocking {
        for (code in listOf(500, 422)) {
            sender = newSender()
            db.clearAllTables()
            repeat(12) { point(t0 - 100_000L + it, speed = 99f) }
            repeat(30) { point(t0 + it) }
            point(t0 + 50_000L, speed = 99f)
            requests.clear()
            server = { batch -> if (batch.any { it.speed == 356 }) error(code) else ok(batch.size) }
            repeat(5) { try { sender.sendAll() } catch (_: IllegalStateException) {}; later(16) }
            val left = db.locationDao().getUnsynced(500)
            assertTrue("con $code quedan ${left.size}", left.all { it.speed == 99f })
        }
    }

    /** Servidor con error para todo: pocos pedidos, y al volver sale todo. */
    @Test fun aBrokenServerGetsFewRequests() = runBlocking {
        repeat(100) { point(t0 + it) }
        server = { error(500) }
        try { sender.sendAll() } catch (_: IllegalStateException) {}
        requests.clear()
        repeat(4) { later(16); try { sender.sendAll() } catch (_: IllegalStateException) {} }
        assertTrue("pedidos: ${requests.size}", requests.size <= 16 && requests.all { it.size == 1 })
        server = { ok(it.size) }
        repeat(2) { later(600); try { sender.sendAll() } catch (_: IllegalStateException) {} }
        assertEquals(0, queued())
    }

    /** Lo que dejó sin enviar el cliente anterior no le llega al nuevo. */
    @Test fun anotherClientNeverGetsWhatWasPending() = runBlocking {
        scope.cancel()
        sender.claimQueue(1)
        point(t0); event("MOB_SOS", t0 + 1); photo(t0 + 2)
        sender.claimQueue(2)
        coEvery { prefs.assetId() } returns "2"
        assertEquals(0, queued())
        assertEquals(3, db.heldDao().count())
        assertTrue(db.locationDao().getTrackSince(0).isEmpty())
        assertTrue(db.eventDao().getUnsynced().isEmpty())
        point(t0 + 10)
        assertEquals(1, sender.sendAll())
        assertEquals(listOf(2L), requests.flatten().map { it.assetId })

        // El teléfono vuelve al primer cliente: ahí sí sale, con su assetID.
        requests.clear()
        coEvery { prefs.assetId() } returns "1"
        assertEquals(3, sender.sendAll())
        assertEquals(setOf(1, 2, 119), requests.flatten().map { it.eventID }.toSet())
        assertTrue(requests.flatten().all { it.assetId == 1L })
        assertEquals("AQID", requests.flatten().single { it.eventID == 119 }.photo)
        assertEquals(0, db.heldDao().count())
    }

    /** Código nuevo para el mismo assetID: no se retiene nada. */
    @Test fun theSameClientKeepsItsQueue() = runBlocking {
        scope.cancel()
        sender.claimQueue(1)
        point()
        sender = newSender()
        sender.claimQueue(1)
        assertEquals(0, db.heldDao().count())
        // La base no guarda el assetID a la vista.
        assertFalse(db.configDao().get("queueOwner")!!.endsWith(":1"))
        assertEquals(1, sender.sendAll())
    }

    /** Un envío en curso del cliente anterior no toma registros del nuevo. */
    @Test fun aRunningSendStopsWhenTheClientChanges() = runBlocking {
        scope.cancel()
        sender.claimQueue(1)
        repeat(600) { point(t0 + it) }
        val arrived = CompletableDeferred<Unit>()
        val go = CompletableDeferred<Unit>()
        server = { arrived.complete(Unit); go.await(); ok(it.size) }
        val running = async(Dispatchers.IO) { runCatching { sender.sendLight() } }
        arrived.await()
        sender.claimQueue(2)
        repeat(3) { point(t0 + 1_000 + it) }
        go.complete(Unit)
        assertTrue(running.await().isFailure)
        assertEquals(1, requests.size)
        assertEquals(3, queued())
        assertEquals("lo confirmado tarde no queda retenido", 100, db.heldDao().count())
    }

    /** También se espacia si el que está colgado es el envío normal. */
    @Test fun quickSendBacksOffBehindAStuckSend() = runBlocking {
        // Sin el ciclo automático: con red, se llevaría el registro antes.
        scope.cancel()
        point()
        val arrived = CompletableDeferred<Unit>()
        server = { arrived.complete(Unit); kotlinx.coroutines.awaitCancellation() }
        every { network.isOnline() } returns true
        val stuck = async(Dispatchers.IO) { sender.sendLight() }
        arrived.await()
        sender.sendQuick(limitMs = 200)
        stuck.cancel()
        server = { ok(it.size) }
        sender.sendQuick(limitMs = 200)
        assertEquals("en espera", 1, queued())
        later(61)
        sender.sendQuick()
        assertEquals(0, queued())
    }

    /** Dormido y con señal que no transmite: se espacia; el envío normal, no. */
    @Test fun quickSendBacksOffWhenItDoesNotFinish() = runBlocking {
        // Sin el ciclo automático: con red, se llevaría el registro antes.
        scope.cancel()
        point()
        server = { kotlinx.coroutines.awaitCancellation() }
        every { network.isOnline() } returns true
        sender.sendQuick(limitMs = 200)
        assertEquals(1, requests.size)
        server = { ok(it.size) }
        sender.sendQuick(limitMs = 200)
        assertEquals("en espera", 1, requests.size)
        later(61)
        sender.sendQuick()
        assertEquals(0, queued())
    }

    /** La antigüedad de una posición conseguida después no se informa como 0. */
    @Test fun lateFixKeepsItsRealAge() = runBlocking {
        val old = event(at = System.currentTimeMillis() - 3_600_000L, noPosition = true)
        val recent = event(at = System.currentTimeMillis() - 60_000L, noPosition = true)
        store.resolveAwaitingFix(-34.7, -58.5)
        assertEquals(255, db.queueDao().row(old.queueId!!)!!.posAge)
        assertTrue(db.queueDao().row(recent.queueId!!)!!.posAge!! in 60..70)
    }

    /** La posición de la activación anterior no se usa como propia. */
    @Test fun positionsOfAnotherDriverAreNotReused() = runBlocking {
        point()
        val last = db.locationDao().lastId()
        assertEquals(null, db.locationDao().getMostRecent(last))
        point()
        assertEquals(last + 1, db.locationDao().getMostRecent(last)!!.id)
    }

    /** El registro lleva la hora en que se generó y la antigüedad real del fix. */
    @Test fun aRecordCarriesItsOwnTimeAndTheAgeOfTheFix() = runBlocking {
        val row = LocationEntity(latitude = -34.6, longitude = -58.4, accuracy = 5f, speed = 10f, heading = 90f,
            altitude = 0.0, battery = 80, timestamp = t0, fixAgeSeconds = 12)
        store.saveLocation(row, recordTimeMs = t0 + 12_000L)
        val sent = db.queueDao().nextLight(emptyList(), 10).single()
        assertEquals((t0 + 12_000L) / 1000, sent.epoch)
        assertEquals(12, sent.posAge)
        assertEquals(1, sent.eventID)
        assertEquals("el recorrido conserva la hora del fix", t0, db.locationDao().getTrackSince(0).single().timestamp)
    }

    /** Los puntos entre dos registros son del teléfono: ni se envían ni cuentan como enviados. */
    @Test fun trackPointsStayInThePhone() = runBlocking {
        val row = LocationEntity(latitude = -34.6, longitude = -58.4, accuracy = 5f, speed = 10f, heading = 90f,
            altitude = 0.0, battery = 80, timestamp = t0)
        store.saveTrackPoint(row)
        val second = store.saveTrackPoint(row.copy(timestamp = t0 + 5_000L))
        assertEquals(0, queued())
        assertTrue(db.locationDao().getUnsynced().isEmpty())
        // El registro usa la fila del mismo fix, no la duplica.
        assertEquals(second, store.saveLocation(row.copy(timestamp = t0 + 5_000L), t0 + 6_000L, trackId = second))
        assertEquals(2, db.locationDao().getTrackSince(0).size)
        assertEquals(listOf(second), db.locationDao().getUnsynced().map { it.id })
        assertEquals(1, sender.sendAll())
        assertTrue(db.locationDao().getUnsynced().isEmpty())
        // Si la fila ya se borró, el registro se guarda igual.
        store.saveLocation(row.copy(timestamp = t0 + 9_000L), t0 + 9_000L, trackId = 9_999L)
        assertEquals(1, queued())
    }

    /** Un punto que queda en el teléfono no le da ubicación a un SOS ante el servidor. */
    @Test fun aTrackPointDoesNotLocateTheSos() = runBlocking {
        val sos = event(noPosition = true)
        sender.sendUrgent(sos.queueId!!)
        store.saveTrackPoint(LocationEntity(latitude = -34.6, longitude = -58.4, accuracy = 5f, speed = 10f, heading = 90f,
            altitude = 0.0, battery = 80, timestamp = t0 + 5_000L))
        assertEquals(1, db.eventDao().sosWithoutPosition())
    }

    /** TDESP: lo común espera al timer; un pedido urgente sale en el acto. */
    @Test fun theDispatchTimerPacesTheSending() = runBlocking {
        every { network.isOnline() } returns true
        point(); sender.requestSend()
        kotlinx.coroutines.delay(500)
        assertEquals("espera al timer", 1, queued())
        sender.requestSend(now = true)
        kotlinx.coroutines.withTimeout(3_000) { while (queued() > 0) kotlinx.coroutines.delay(20) }
        assertEquals(1, requests.size)
    }
}
