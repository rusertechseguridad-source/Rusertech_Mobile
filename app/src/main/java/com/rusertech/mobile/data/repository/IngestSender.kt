package com.rusertech.mobile.data.repository

import android.content.Context
import android.os.SystemClock
import com.rusertech.mobile.data.local.db.AttachmentDao
import com.rusertech.mobile.data.local.db.LocationDao
import com.rusertech.mobile.data.local.db.QueueDao
import com.rusertech.mobile.data.local.db.QueueRow
import com.rusertech.mobile.data.local.prefs.UserPreferences
import com.rusertech.mobile.data.remote.api.IngestMapper
import com.rusertech.mobile.data.remote.api.IngestPoint
import com.rusertech.mobile.data.remote.api.TrackingApi
import com.rusertech.mobile.di.ApplicationScope
import com.rusertech.mobile.util.Countdown
import com.rusertech.mobile.util.DataUsage
import com.rusertech.mobile.util.Evento
import com.rusertech.mobile.util.NetworkUtil
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Vacía la cola `events` hacia `POST /ingest` (diseño acordado con Matías,
 * 26/12/2026). Cada fila es un registro ya armado; con un 200 se borran
 * exactamente las filas confirmadas ([RecordStore.delivered]).
 *
 * Orden de cada ciclo:
 * 1. los SOS, en su propio lote: nada los puede trabar;
 * 2. posiciones y eventos juntos, por hora, en lotes;
 * 3. los registros sin ninguna posición, aparte;
 * 4. las fotos, de a una y con su propio candado: con mala señal tardan
 *    minutos y no frenan a lo anterior.
 *
 * Cuándo: mientras quede algo pendiente, cada [CHECK_EVERY_MS] si hay red
 * (timer de despacho, TDESP). Un SOS no lo espera ([sendUrgent]). Con el servidor caído o la conexión cortada se
 * espera [RETRY_DELAY_MS] y se prueba con un lote chico, para no gastar datos
 * reenviando la cola entera. Con el teléfono dormido este ciclo se detiene
 * solo (no despierta al procesador); WorkManager es el respaldo.
 *
 * Respuestas:
 * - 400, 413, 422 o 500: el lote se parte a la mitad hasta aislar el registro
 *   que falla; el resto sale. El rechazado queda en el teléfono y se vuelve a
 *   probar a los 10 minutos ([REJECT_QUARANTINE_MS]); un SOS, al minuto.
 * - 401 / 403: cortan el ciclo (403 = acceso revocado).
 */
@Singleton
class IngestSender @Inject constructor(
    @ApplicationContext private val context: Context,
    private val store: RecordStore,
    private val queueDao: QueueDao,
    private val locationDao: LocationDao,
    private val attachmentDao: AttachmentDao,
    private val api: TrackingApi,
    private val prefs: UserPreferences,
    private val networkUtil: NetworkUtil,
    @ApplicationScope private val appScope: CoroutineScope
) {
    /** Envío liviano: SOS, eventos y posiciones. */
    private val mutex = Mutex()
    private val photoMutex = Mutex()

    @Volatile
    private var photoJob: Job? = null

    /** Aviso de "hay algo nuevo en la cola"; varios avisos juntos valen por uno. */
    private val wake = Channel<Unit>(Channel.CONFLATED)

    /** Ídem, para lo que no espera al timer de despacho. */
    private val hurry = Channel<Unit>(Channel.CONFLATED)

    /** Referencia del timer de despacho (TDESP), reloj monotónico. */
    private val dispatchAnchor = SystemClock.elapsedRealtime()

    /** Próximo vencimiento del timer de despacho, para la pantalla (reloj monotónico). */
    fun nextDispatchAt(nowMs: Long = SystemClock.elapsedRealtime()): Long =
        nowMs + Countdown.untilNextTick(dispatchAnchor, CHECK_EVERY_MS, nowMs)

    /**
     * SOS que están saliendo en este momento (envío urgente o lote). El
     * urgente corre sin el candado: sin esto, el mismo SOS podía salir dos
     * veces.
     */
    private val inFlight: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    /** Foto que falló → (próximo intento permitido, espera actual), reloj monotónico. */
    private val photoBackoff = ConcurrentHashMap<Long, Pair<Long, Long>>()

    /**
     * Registros rechazados → hasta cuándo no se vuelven a probar (reloj
     * monotónico). Vive en memoria: al reiniciar el proceso se prueban otra vez.
     */
    private val rejected = ConcurrentHashMap<Long, Hold>()

    /** Espera de un registro rechazado; se duplica con cada rechazo. */
    private class Hold(val until: Long, val waitMs: Long)

    /** Envío con el teléfono dormido ([sendQuick]): espera después de un corte por tiempo. */
    @Volatile private var quickBlockedUntil = 0L
    @Volatile private var quickWaitMs = 0L
    /** Sube con cada 200: dice si un envío en curso está avanzando. */
    @Volatile private var okCount = 0L

    /** Hasta cuándo no se prueban los registros sin posición (el servidor no los tomó). */
    @Volatile
    private var withoutPositionBlockedUntil = 0L

    /** El servidor no contestó o no tomaba nada: hasta cuándo se espera. */
    @Volatile
    private var pausedUntil = 0L

    /** Registros por lote: chico después de una falla, normal con el primer 200. */
    @Volatile
    private var batchSize = MAX_BATCH

    /** El último ciclo no pudo entregar nada: se tantea de a un registro. */
    @Volatile private var probing = false

    /** Última purga (reloj monotónico): como mucho una cada [PURGE_EVERY_MS]. */
    @Volatile
    private var lastPurgeAt = 0L

    init {
        appScope.launch {
            for (signal in wake) drain()
        }
        // Lo que haya quedado de antes de que arrancara el proceso.
        wake.trySend(Unit)
    }

    /**
     * Pide un envío sin esperarlo (al guardar un registro). Sale cuando vence
     * el timer de despacho, como mucho en [CHECK_EVERY_MS]; con [now], ya.
     */
    fun requestSend(now: Boolean = false) {
        if (now) hurry.trySend(Unit)
        wake.trySend(Unit)
    }

    /** Mientras quede algo en la cola, un ciclo por cada vencimiento del timer. */
    private suspend fun drain() {
        while (true) {
            waitForDispatch()
            val pending = try {
                step()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w(TAG, "Ciclo de envío interrumpido", e)
                true
            }
            if (!pending) return
        }
    }

    /**
     * Espera al timer de despacho (TDESP, pedido de Matías del 31/12/2026: los
     * envíos salen cada 5 s, a ritmo fijo) o a un pedido urgente. El timer es
     * una cuenta sobre el reloj: sin nada pendiente no gasta nada.
     */
    private suspend fun waitForDispatch() {
        val wait = nextDispatchAt() - SystemClock.elapsedRealtime()
        // Recién vencido (la espera terminó un instante antes): toca el siguiente.
        val ms = if (wait < DISPATCH_MARGIN_MS) wait + CHECK_EVERY_MS else wait
        withTimeoutOrNull(ms) { hurry.receive() }
    }

    /** Un ciclo; true si todavía queda algo en la cola. */
    private suspend fun step(): Boolean {
        purgeIfDue()
        // También sin nada pendiente: deja anotado de quién es la cola.
        assetIfActive()
        if (queueDao.count() == 0) return false
        if (networkUtil.isOnline() && !paused()) {
            try {
                mutex.withLock { sendLightLocked() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // La espera ya quedó anotada (sendLightLocked).
            }
            if (!paused() && photoJob?.isActive != true) photoJob = appScope.launch {
                try {
                    sendPhotosIfFree()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) { }
            }
        }
        return queueDao.count() > 0
    }

    private fun paused() = SystemClock.elapsedRealtime() < pausedUntil

    private fun pause(ms: Long) {
        pausedUntil = SystemClock.elapsedRealtime() + ms
        batchSize = PROBE_BATCH
    }

    /** Envía todo lo pendiente. Lanza si quedó algo liviano sin enviar por un error. */
    suspend fun sendAll(): Int {
        purgeIfDue()
        return sendLight() + sendPhotosIfFree()
    }

    /** Ídem, sin las fotos. */
    suspend fun sendLight(): Int = mutex.withLock { sendLightLocked() }

    /**
     * Envío dentro del wakelock del latido. Con señal que no transmite, cada
     * intento gasta batería para nada: tope de [QUICK_SEND_MS] y, si no
     * alcanza, los siguientes se espacian (1, 2, hasta 5 min). El envío normal,
     * sin wakelock, sigue a su ritmo.
     */
    suspend fun sendQuick(limitMs: Long = QUICK_SEND_MS) {
        if (!networkUtil.isOnline() || paused()) return
        if (SystemClock.elapsedRealtime() < quickBlockedUntil) return
        // Con un envío normal en curso se espera a que termine; si avanza, su
        // demora no cuenta como falla.
        val busy = mutex.isLocked
        val before = okCount
        val finished = withTimeoutOrNull(limitMs) {
            try {
                sendLight()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) { }
            true
        }
        if (finished == true) {
            quickWaitMs = 0L
        } else if (okCount == before) {
            // El lote no entró en el tiempo: el próximo, chico.
            if (!busy) batchSize = PROBE_BATCH
            quickWaitMs = if (quickWaitMs == 0L) QUICK_WAIT_START_MS else (quickWaitMs * 2).coerceAtMost(QUICK_WAIT_MAX_MS)
            quickBlockedUntil = SystemClock.elapsedRealtime() + quickWaitMs
        }
    }

    /** assetID al que pertenece la cola, y si eso ya quedó guardado. */
    @Volatile private var claimedFor: Long? = null
    @Volatile private var ownerSaved = false
    private val claimMutex = Mutex()

    /**
     * assetID, solo con el teléfono activado y la cola a su nombre: sin sesión
     * no sale nada, y lo de otro cliente tampoco.
     */
    private suspend fun assetIfActive(): Long? {
        val asset = (if (prefs.isDeviceActivated()) prefs.assetId()?.toLongOrNull() else null) ?: return null
        return try {
            claimQueue(asset)
            asset
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.e(TAG, "No se pudo confirmar de quién es la cola: no se envía", e)
            null
        }
    }

    /**
     * Pone la cola a nombre de [asset]; lo que otra activación dejó sin enviar
     * queda retenido ([RecordStore.claimQueue]). Se llama al activar, antes de
     * que se registre nada nuevo, y se controla en cada envío.
     */
    suspend fun claimQueue(asset: Long) {
        if (claimedFor == asset && ownerSaved) return
        claimMutex.withLock {
            if (claimedFor == asset && ownerSaved) return
            when (store.queueOwner(asset)) {
                RecordStore.QueueOwner.SAME -> ownerSaved = true
                // Primera vez: lo que haya es de este teléfono. Si no se puede
                // anotar, se envía igual y se vuelve a probar.
                RecordStore.QueueOwner.UNKNOWN -> ownerSaved = try {
                    store.claimQueue(asset)
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    android.util.Log.w(TAG, "No se pudo anotar de quién es la cola", e)
                    false
                }
                RecordStore.QueueOwner.OTHER -> {
                    // Las fotos que siguen en un archivo también son del anterior.
                    adoptPhotos()
                    // Corta desde ya un envío que siga en curso.
                    claimedFor = null
                    store.claimQueue(asset)
                    ownerSaved = true
                    try {
                        prefs.clearPreviousClient()
                    } catch (e: IOException) {
                        android.util.Log.w(TAG, "Quedaron ajustes del cliente anterior", e)
                    }
                }
            }
            claimedFor = asset
        }
    }

    /**
     * Un envío que venía de la activación anterior no puede tomar registros de
     * la nueva. IOException: se trata como una conexión cortada.
     */
    private fun checkStillOwner(asset: Long) {
        if (claimedFor != asset) throw IOException("El teléfono cambió de activación")
    }

    /**
     * Un SOS: sale solo, en un lote de un registro, sin esperar el candado ni
     * la cola. true si el servidor lo tomó (ahora o antes).
     */
    suspend fun sendUrgent(queueId: Long): Boolean {
        val asset = assetIfActive() ?: return false
        // Ya sale en un lote (o ya lo manda otro envío urgente).
        if (!inFlight.add(queueId)) return false
        return try {
            // Un lote pudo entregarlo entre que se guardó y que se tomó.
            val row = queueDao.row(queueId) ?: return true
            val taken = post(asset, listOf(row)) == HTTP_OK
            if (taken) onAccepted(listOf(row))
            taken
        } catch (e: IOException) {
            false
        } finally {
            inFlight.remove(queueId)
        }
    }

    /** Registros que cambiaron (recibieron su posición): se prueban ya. */
    fun retryNow(queueIds: List<Long>) {
        queueIds.forEach { rejected.remove(it) }
        requestSend(now = true)
    }

    private suspend fun sendLightLocked(): Int {
        val asset = assetIfActive() ?: return 0
        if (queueDao.count() == 0) return 0
        val cycle = Cycle()
        return try {
            sendCycle(asset, cycle)
        } catch (e: CancellationException) {
            throw e
        } catch (e: EventRepository.AccessRevokedException) {
            pause(REVOKED_DELAY_MS)
            throw e
        } catch (e: NotSentException) {
            // La espera, si hacía falta, ya está puesta.
            throw e
        } catch (e: Exception) {
            // Conexión cortada, 401 o la base sin lugar para marcar lo enviado.
            pause(RETRY_DELAY_MS)
            throw e
        } finally {
            if (cycle.posts > 0) sampleData()
        }
    }

    private suspend fun sampleData() {
        runCatching { DataUsage.sample(prefs, prefs.authorizationSnapshot()?.id) }
    }

    /** Fotos pendientes; si otro ciclo ya las está subiendo, no hace nada. */
    private suspend fun sendPhotosIfFree(): Int {
        val asset = assetIfActive() ?: return 0
        if (!photoMutex.tryLock()) return 0
        return try {
            sendPhotos(asset)
        } finally {
            photoMutex.unlock()
        }
    }

    // ------------------------------------------------------------------
    // Limpieza
    // ------------------------------------------------------------------

    /** Limpieza de lo ya enviado; también corre con el teléfono dado de baja. */
    suspend fun purgeIfDue() {
        val now = SystemClock.elapsedRealtime()
        if (lastPurgeAt != 0L && now - lastPurgeAt < PURGE_EVERY_MS) return
        lastPurgeAt = now
        val current = prefs.authorizationSnapshot()?.id
        adoptPhotos()
        store.purge(current, System.currentTimeMillis())
        deleteOrphanPhotos()
        deleteSharedMap(current)
    }

    /**
     * Fotos de versiones anteriores, guardadas en un archivo: pasan a la cola
     * y el archivo lo borra [deleteOrphanPhotos]. Sin archivo, la foto no se
     * va a poder enviar nunca: se borra su fila.
     */
    private suspend fun adoptPhotos() {
        for (row in attachmentDao.getNotQueued()) {
            val file = File(row.localPath)
            if (!withContext(Dispatchers.IO) { file.exists() }) {
                android.util.Log.e(TAG, "Foto ${row.id} sin archivo: se descarta")
                attachmentDao.deleteByIds(listOf(row.id))
                continue
            }
            // Un error de lectura puede ser pasajero: queda para la próxima.
            val jpeg = try {
                withContext(Dispatchers.IO) { file.readBytes() }
            } catch (e: IOException) { continue }
            store.queueOldPhoto(row, jpeg, prefs.lastForeignPositionId())
        }
    }

    /**
     * Imagen del mapa que se compartió: se borra a las 24 h, o al cerrar el
     * recorrido con unos minutos de margen (WhatsApp puede estar leyéndola).
     */
    private suspend fun deleteSharedMap(current: String?) = withContext(Dispatchers.IO) {
        val maxAge = if (current == null) SHARED_MIN_AGE_MS else 24 * 3_600_000L
        val cutoff = System.currentTimeMillis() - maxAge
        File(context.cacheDir, SHARED_DIR).listFiles()
            ?.filter { it.lastModified() < cutoff }?.forEach { it.delete() }
    }

    /**
     * Archivos de foto que ya no usa nadie (la foto está en la cola o se
     * entregó). Solo los de más de [ORPHAN_MIN_AGE_MS]: una foto recién
     * comprimida existe en disco un momento antes de pasar a la cola.
     */
    private suspend fun deleteOrphanPhotos() {
        val dir = File(context.filesDir, PHOTO_DIR)
        val cutoff = System.currentTimeMillis() - ORPHAN_MIN_AGE_MS
        val old = withContext(Dispatchers.IO) {
            dir.listFiles()?.filter { it.lastModified() < cutoff }
        }.orEmpty()
        if (old.isEmpty()) return
        val pending = attachmentDao.getNotQueued().map { it.localPath }.toSet()
        withContext(Dispatchers.IO) {
            old.filter { it.absolutePath !in pending }.forEach { it.delete() }
        }
    }

    // ------------------------------------------------------------------
    // Envío liviano
    // ------------------------------------------------------------------

    /** Ids en cuarentena todavía vigente (como mucho [MAX_SKIP], límite de SQLite). */
    private fun activeSkip(): List<Long> {
        val now = SystemClock.elapsedRealtime()
        return rejected.entries.filter { it.value.until > now }.map { it.key }.take(MAX_SKIP)
    }

    /** Quedó algo sin salir, sin una falla nueva de conexión o de la base. */
    private class NotSentException(message: String) : IllegalStateException(message)

    /** Lo que va pasando en un ciclo del envío liviano. */
    private class Cycle {
        var posts = 0
        var failsInARow = 0
        var maxFails = MAX_FAILS_IN_A_ROW
        var anySuccess = false
        /** El servidor no está tomando nada: no se insiste en este ciclo. */
        var aborted = false
        /** Registros que fallaron solos, con su código HTTP. */
        val failed = mutableListOf<Pair<QueueRow, Int>>()
    }

    /** Lanza al final si algo quedó sin salir por un error. */
    private suspend fun sendCycle(asset: Long, cycle: Cycle): Int {
        var sent = 0
        try {
            sent += sendPendingSos(asset, cycle)
            // Una falla del lote de SOS no corta el resto del ciclo.
            cycle.aborted = false
            cycle.failsInARow = 0
            if (probing) { batchSize = 1; cycle.maxFails = MAX_FAILS_PROBING }
            if (paused()) throw NotSentException("Ingesta en pausa por errores del servidor")
            while (!cycle.aborted) {
                val limit = batchSize
                val skip = (activeSkip() + cycle.failed.map { it.first.id }).distinct().take(MAX_SKIP)
                val rows = queueDao.nextLight(skip, limit)
                if (rows.isEmpty()) break
                sent += sendSplitting(asset, rows, cycle)
                if (rows.size < limit) break
            }
            if (!cycle.aborted) sent += sendWithoutPosition(asset, cycle)
            if (!cycle.anySuccess && cycle.failed.any { it.second in SPLIT_CODES }) sent += probeNewest(asset, cycle)
        } finally {
            quarantineFailed(cycle)
        }
        if (cycle.aborted || (cycle.failed.isNotEmpty() && !cycle.anySuccess)) {
            pause(RETRY_DELAY_MS)
            probing = !cycle.anySuccess
            throw NotSentException("Ingesta: el servidor no toma los registros")
        }
        if (cycle.failed.isNotEmpty()) {
            throw NotSentException("Ingesta: ${cycle.failed.size} registros sin tomar")
        }
        return sent
    }

    /**
     * Fallaron los más viejos y no entró ninguno: se prueba uno solo, el más
     * nuevo. Si el servidor lo toma, el problema es de aquellos registros:
     * esperan aparte y la cola sigue. Si no, el que falla es el servidor.
     */
    private suspend fun probeNewest(asset: Long, cycle: Cycle): Int {
        val row = queueDao.newestLight() ?: return 0
        if (cycle.failed.any { it.first.id == row.id } || row.id in activeSkip()) return 0
        cycle.posts++
        val code = post(asset, listOf(row))
        if (code != HTTP_OK) { checkAuth(code); return 0 }
        onAccepted(listOf(row))
        cycle.anySuccess = true
        cycle.aborted = false
        return 1
    }

    /**
     * Los que fallaron solos esperan antes de volver a probarse, cada vez más.
     * Con un 500 o un 413 y ninguno tomado no se sabe si falla el registro o
     * el servidor: esperan desde 1 minuto, para que el próximo ciclo pruebe
     * otros. Un SOS espera poco, y en ese caso nada.
     */
    private suspend fun quarantineFailed(cycle: Cycle) {
        for ((row, code) in cycle.failed) {
            // Recibió su posición mientras viajaba sin ella: se prueba ya.
            if (row.lat == null && queueDao.row(row.id)?.lat != null) continue
            val sos = row.eventID == SOS_ID
            val unknown = code !in RECORD_CODES && !cycle.anySuccess
            // Servidor caído (502, 503...), o un SOS sin culpable claro.
            if (unknown && (sos || code !in SPLIT_CODES)) continue
            val start = if (sos || unknown) SOS_QUARANTINE_MS else REJECT_QUARANTINE_MS
            // Sin ninguno tomado, el tope es bajo: al arreglarse el servidor
            // no puede quedar nada esperando horas.
            val max = if (sos || !cycle.anySuccess) REJECT_QUARANTINE_MS else REJECT_QUARANTINE_MAX_MS
            val previous = rejected[row.id]?.waitMs
            val wait = if (previous == null) start else (previous * 2).coerceIn(start, max)
            rejected[row.id] = Hold(SystemClock.elapsedRealtime() + wait, wait)
        }
        if (cycle.failed.isNotEmpty()) {
            android.util.Log.e(TAG, "/ingest no tomó ${cycle.failed.size} registros (HTTP " +
                "${cycle.failed.map { it.second }.distinct()}): quedan en el teléfono")
        }
    }

    private suspend fun sendPendingSos(asset: Long, cycle: Cycle): Int {
        val claimed = queueDao.nextSos(activeSkip(), MAX_SOS).filter { inFlight.add(it.id) }
        if (claimed.isEmpty()) return 0
        try {
            // Ya tomados, se confirma que sigan en la cola: el urgente pudo
            // terminar entre la lectura y la toma.
            val still = queueDao.stillQueued(claimed.map { it.id }).toSet()
            val rows = claimed.filter { it.id in still }
            return if (rows.isEmpty()) 0 else sendSplitting(asset, rows, cycle)
        } finally {
            inFlight.removeAll(claimed.map { it.id }.toSet())
        }
    }

    /**
     * Registros sin `lat`/`lon`. No está confirmado que el servidor los tome
     * (P-88): si los rechaza, quedan guardados y se prueban cada
     * [REJECT_QUARANTINE_MS], sin partir el lote ni frenar a los demás.
     */
    private suspend fun sendWithoutPosition(asset: Long, cycle: Cycle): Int {
        if (SystemClock.elapsedRealtime() < withoutPositionBlockedUntil) return 0
        val rows = queueDao.nextWithoutPosition(batchSize)
        if (rows.isEmpty()) return 0
        cycle.posts++
        val code = post(asset, rows)
        if (code == HTTP_OK) {
            onAccepted(rows)
            cycle.anySuccess = true
            return rows.size
        }
        checkAuth(code)
        // Con el servidor caído no se sabe si los rechaza: se prueba antes.
        val rejected = code in RECORD_CODES || cycle.anySuccess
        withoutPositionBlockedUntil = SystemClock.elapsedRealtime() +
            if (rejected) REJECT_QUARANTINE_MS else SOS_QUARANTINE_MS
        android.util.Log.e(TAG, "/ingest no tomó ${rows.size} registros sin posición (HTTP $code): quedan en el teléfono")
        return 0
    }

    /**
     * Manda [rows] en un lote. Si el servidor no lo toma, lo parte a la mitad
     * hasta aislar el registro que falla: el resto sale igual. Si no toma nada
     * ([MAX_FAILS_IN_A_ROW] rechazos seguidos), corta el ciclo. Un corte de
     * conexión (IOException), un 401 o un 403 salen como excepción.
     */
    private suspend fun sendSplitting(asset: Long, rows: List<QueueRow>, cycle: Cycle): Int {
        if (cycle.aborted) return 0
        cycle.posts++
        val code = post(asset, rows)
        if (code == HTTP_OK) {
            onAccepted(rows)
            cycle.failsInARow = 0
            cycle.anySuccess = true
            return rows.size
        }
        checkAuth(code)
        cycle.failsInARow++
        if (rows.size == 1) cycle.failed += rows[0] to code
        if (code !in SPLIT_CODES || cycle.failsInARow >= cycle.maxFails) {
            cycle.aborted = true
            return 0
        }
        if (rows.size == 1) return 0
        val mid = rows.size / 2
        return sendSplitting(asset, rows.subList(0, mid), cycle) +
            sendSplitting(asset, rows.subList(mid, rows.size), cycle)
    }

    /** Código HTTP del lote, o [CODE_UNREADABLE] si la respuesta no se entiende. */
    private suspend fun post(asset: Long, rows: List<QueueRow>): Int = try {
        checkStillOwner(asset)
        val response = api.ingestPoints(rows.map { IngestMapper.record(asset, it) })
        if (response.isSuccessful) {
            logRepeated(response.body()?.accepted, rows.map { it.eventID })
            HTTP_OK
        } else {
            response.errorBody()?.close()
            response.code()
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        throw e
    } catch (e: Exception) {
        android.util.Log.e(TAG, "/ingest: respuesta ilegible", e)
        CODE_UNREADABLE
    }

    /**
     * Un 200 entrega todo el lote. Lo que no suma en `accepted` ya estaba en el
     * servidor, o no lo aceptó: con los eventID se sabe cuál mirar.
     */
    private fun logRepeated(accepted: Int?, eventIds: List<Int>) {
        if (accepted == null || accepted < eventIds.size) {
            android.util.Log.w(TAG, "/ingest respondió 200 con accepted=$accepted de ${eventIds.size}, eventID ${eventIds.distinct()}")
        }
    }

    /** 401 y 403 cortan el ciclo (403 = acceso revocado por el operador). */
    private suspend fun checkAuth(code: Int) {
        when (code) {
            403 -> {
                prefs.setEventSyncAuthFailed(true)
                throw EventRepository.AccessRevokedException()
            }
            401 -> {
                prefs.setEventSyncAuthFailed(true)
                throw IllegalStateException("Ingesta falló con HTTP 401")
            }
        }
    }

    /** Sin cancelación a mitad: un 200 ya recibido no se vuelve a mandar. */
    private suspend fun onAccepted(rows: List<QueueRow>) = withContext(NonCancellable) {
        val events = rows.filter { it.eventID != Evento.EVENTO_POSICION }
        // Custodia: un SOS demorado no deja ningún aviso en pantalla.
        val hideSos = events.any { it.eventID == SOS_ID } && prefs.isCustodyProfile()
        DeliveryNotes.onDelivered(
            prefs, events.map { it.epoch * 1000 },
            noticeable = events.filter { !hideSos || it.eventID != SOS_ID }.map { it.epoch * 1000 }
        )
        store.delivered(rows.map { it.id })
        rows.forEach { rejected.remove(it.id) }
        batchSize = MAX_BATCH
        probing = false
        okCount++
        markOk()
    }

    // ------------------------------------------------------------------
    // Fotos
    // ------------------------------------------------------------------

    /**
     * Cada foto en su lote de un registro, de a una para no tener varias en
     * memoria. Con un error, la foto espera ([photoFailed]) y se sigue con la
     * próxima; un corte de conexión termina la tanda.
     */
    private suspend fun sendPhotos(asset: Long): Int {
        var sent = 0
        val now = SystemClock.elapsedRealtime()
        // Las que están en espera se saltean en la consulta: no ocupan el
        // lugar de las que sí pueden salir.
        val waiting = photoBackoff.filterValues { it.first > now }.keys.take(MAX_SKIP)
        val ids = queueDao.nextPhotoIds(waiting, MAX_PHOTOS_PER_CYCLE)
        if (ids.isEmpty()) return 0
        try {
            for (id in ids) {
                val record = buildPhoto(asset, id) ?: continue
                val response = try {
                    checkStillOwner(asset)
                    api.ingestPoints(listOf(record))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IOException) {
                    photoFailed(id)
                    break
                } catch (e: Exception) {
                    // Respuesta que no se entiende: no prueba que la foto se guardó.
                    android.util.Log.e(TAG, "/ingest: respuesta ilegible para la foto $id", e)
                    photoFailed(id)
                    continue
                }
                val code = response.code()
                response.errorBody()?.close()
                if (response.isSuccessful) {
                    logRepeated(response.body()?.accepted, listOf(record.eventID))
                    // Si no se puede marcar (memoria llena), la foto espera
                    // antes de volver a salir: pesa cientos de KB.
                    photoFailed(id)
                    withContext(NonCancellable) { store.delivered(listOf(id)) }
                    photoBackoff.remove(id)
                    markOk()
                    sent++
                    continue
                }
                photoFailed(id)
                checkAuth(code)
                android.util.Log.e(TAG, "/ingest no tomó la foto $id (HTTP $code): queda en el teléfono")
            }
        } finally {
            sampleData()
        }
        return sent
    }

    private fun photoFailed(id: Long) {
        val previous = photoBackoff[id]?.second ?: 0L
        val wait = if (previous == 0L) PHOTO_BACKOFF_START_MS else (previous * 2).coerceAtMost(PHOTO_BACKOFF_MAX_MS)
        photoBackoff[id] = (SystemClock.elapsedRealtime() + wait) to wait
    }

    /**
     * Registro de una foto; null si ya no está en la cola. Sacada sin ninguna
     * posición conocida, sale sin `lat`/`lon`; si el servidor no la tomó así,
     * los intentos siguientes usan la última posición que haya.
     */
    private suspend fun buildPhoto(asset: Long, id: Long): IngestPoint? {
        val row = queueDao.row(id) ?: return null
        val jpeg = try {
            queueDao.photo(id)
        } catch (e: android.database.sqlite.SQLiteException) {
            android.util.Log.e(TAG, "La foto $id no se pudo leer", e)
            null
        }
        if (jpeg == null) { photoFailed(id); return null }
        val last = if (row.lat == null && photoBackoff.containsKey(id)) locationDao.getMostRecent(prefs.lastForeignPositionId()) else null
        val complete = if (last == null) row else row.copy(
            lat = IngestMapper.round5(last.latitude), lon = IngestMapper.round5(last.longitude)
        )
        return IngestMapper.record(asset, complete, jpeg)
    }

    @Volatile
    private var lastOkWrittenAt = 0L

    /** Anota el último 200 para las métricas, como mucho una vez cada 30 s. */
    private suspend fun markOk() {
        val now = System.currentTimeMillis()
        if (now - lastOkWrittenAt in 0 until 30_000L) return
        lastOkWrittenAt = now
        prefs.setLastIngestOkAt(now)
    }

    companion object {
        private const val TAG = "IngestSender"
        /** Carpeta donde se comprimen las fotos (la misma de AttachmentRepository). */
        private const val PHOTO_DIR = "cargo_photos"
        /** Carpeta de la caché con lo que se comparte (la misma de MapScreen). */
        private const val SHARED_DIR = "shared"
        private const val SHARED_MIN_AGE_MS = 15 * 60_000L
        /** Timer de despacho (TDESP): cada cuánto sale lo pendiente (Matías, 31/12/2026). */
        const val CHECK_EVERY_MS = 5_000L
        private const val DISPATCH_MARGIN_MS = 100L
        /** Espera después de una falla del servidor o de la conexión. */
        const val RETRY_DELAY_MS = 15_000L
        /** Espera después de un 403 (el operador revocó el acceso); corta, por si se reactiva. */
        const val REVOKED_DELAY_MS = 60_000L
        /** Registros por lote; con más pendiente, el siguiente sale enseguida. */
        const val MAX_BATCH = 500
        /** Lote de prueba después de una falla. */
        const val PROBE_BATCH = 25
        private const val MAX_SOS = 100
        private const val SOS_ID = Evento.EVENTO_PANICO
        /** Fotos por ciclo (cada una en su pedido). */
        const val MAX_PHOTOS_PER_CYCLE = 5
        /** Espera de una foto que falló: 1 min, después el doble, hasta 1 h. */
        const val PHOTO_BACKOFF_START_MS = 60_000L
        const val PHOTO_BACKOFF_MAX_MS = 3_600_000L
        /** Registro rechazado: se prueba a los 10 min, después el doble, hasta 6 h. */
        const val REJECT_QUARANTINE_MS = 10 * 60_000L
        const val REJECT_QUARANTINE_MAX_MS = 6 * 3_600_000L
        /** Tope del envío dentro del wakelock del latido y espera si no alcanza. */
        const val QUICK_SEND_MS = 10_000L
        private const val QUICK_WAIT_START_MS = 60_000L
        private const val QUICK_WAIT_MAX_MS = 5 * 60_000L
        /** Un SOS rechazado se vuelve a probar al minuto, después el doble, hasta 10 min. */
        const val SOS_QUARANTINE_MS = 60_000L
        private const val HTTP_OK = 200
        private const val CODE_UNREADABLE = -1
        /** El rechazo es del registro, no del servidor. */
        private val RECORD_CODES = setOf(400, 422)
        /** El problema puede ser de un registro o del tamaño: vale partir el lote. */
        private val SPLIT_CODES = setOf(400, 413, 422, 500)
        /** Rechazos seguidos antes de cortar: aislar uno entre 500 lleva 10, más un margen. */
        const val MAX_FAILS_IN_A_ROW = 14
        /** Ídem mientras no entra nada: pocos pedidos, de un registro. */
        const val MAX_FAILS_PROBING = 3
        /** Ids salteados por consulta (SQLite admite hasta 999 parámetros). */
        const val MAX_SKIP = 900
        const val PURGE_EVERY_MS = 5 * 60_000L
        /** Antigüedad mínima de un archivo de foto para tomarlo como huérfano. */
        const val ORPHAN_MIN_AGE_MS = 60 * 60_000L
    }
}
