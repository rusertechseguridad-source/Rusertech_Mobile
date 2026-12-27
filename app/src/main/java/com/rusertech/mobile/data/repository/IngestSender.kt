package com.rusertech.mobile.data.repository

import android.content.Context
import android.os.SystemClock
import com.rusertech.mobile.data.local.db.AttachmentDao
import com.rusertech.mobile.data.local.db.AttachmentEntity
import com.rusertech.mobile.data.local.db.EventDao
import com.rusertech.mobile.data.local.db.EventEntity
import com.rusertech.mobile.data.local.db.LocationDao
import com.rusertech.mobile.data.local.db.LocationEntity
import com.rusertech.mobile.data.local.prefs.UserPreferences
import com.rusertech.mobile.data.remote.api.IngestMapper
import com.rusertech.mobile.data.remote.api.IngestPoint
import com.rusertech.mobile.data.remote.api.TrackingApi
import com.rusertech.mobile.di.ApplicationScope
import com.rusertech.mobile.domain.model.EventType
import com.rusertech.mobile.util.BatteryUtil
import com.rusertech.mobile.util.DataUsage
import com.rusertech.mobile.util.NetworkUtil
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 1.3.0, servidor propio: envío de lo pendiente a `POST /ingest` (decisión de
 * Gustavo, 15/12/2026: siempre en lote).
 *
 * 1. Los SOS pendientes salen primero, en su propio lote: ningún otro
 *    registro (una posición inválida, un lote grande) los puede trabar.
 * 2. Eventos y posiciones salen juntos en un lote, sea 1 registro o cientos,
 *    ordenado por hora.
 * 3. Después, con su propio candado (no frenan a lo anterior), cada foto sale en su propio lote de un registro (campo `photo`
 *    en base64, hasta ~700 KB). Una foto que falla no frena a las demás ni
 *    al envío liviano, y no se vuelve a probar hasta que pase su espera
 *    ([photoBackoffMs]), para no gastar datos subiendo lo mismo una y otra vez.
 *
 * Dentro del teléfono cada registro se identifica por su id de Room: con ese
 * id se marca o se borra lo que el servidor confirmó. El id no se envía.
 *
 * Respuestas del envío liviano:
 * - 200: eventos y posiciones quedan marcados como enviados.
 * - 400, 413, 422 o 500: el lote se parte a la mitad hasta aislar el registro
 *   que falla; el resto sale. Los rechazados quedan en Room y se vuelven a
 *   probar a los 10 minutos ([REJECT_QUARANTINE_MS]); un SOS, al minuto. Si
 *   el servidor no toma nada, el ciclo se corta y espera [RETRY_DELAY_MS].
 * - 401 / 403: como en la API anterior (403 = acceso revocado).
 * - Timeout o corte de conexión con red: se reintenta cada
 *   [RETRY_DELAY_MS] mientras quede algo pendiente.
 *
 * Borrado (decisión de Gustavo, 15/12/2026):
 * - foto con 200: se borra el archivo (lo pesado); la fila queda marcada como
 *   subida para el historial de "Fotos de carga";
 * - lo enviado del recorrido en curso se conserva para el mapa y las
 *   métricas; lo enviado de recorridos cerrados se borra en cada ciclo.
 */
@Singleton
class IngestSender @Inject constructor(
    @ApplicationContext private val context: Context,
    private val locationDao: LocationDao,
    private val eventDao: EventDao,
    private val attachmentDao: AttachmentDao,
    private val api: TrackingApi,
    private val prefs: UserPreferences,
    private val networkUtil: NetworkUtil,
    @ApplicationScope private val appScope: CoroutineScope
) {
    /** Envío liviano: SOS, eventos y posiciones. */
    private val mutex = Mutex()

    /** Fotos, aparte: con mala señal tardan minutos y no pueden frenar lo liviano. */
    private val photoMutex = Mutex()

    @Volatile
    private var retryJob: Job? = null

    /**
     * Eventos que están saliendo en este momento (envío urgente o lote). El
     * urgente corre sin el candado: sin esto, un SOS podía salir dos veces,
     * solo y dentro del lote de un punto que llegaba en el mismo instante.
     */
    private val inFlight: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    /** Foto que falló → (próximo intento permitido, espera actual), reloj monotónico. */
    private val photoBackoff = ConcurrentHashMap<Long, Pair<Long, Long>>()

    /**
     * Eventos y posiciones rechazados con 400 → hasta cuándo no se vuelven a
     * probar (reloj monotónico). Sin esto, cada punto nuevo reenviaría los
     * mismos rechazados de a uno. Vive en memoria: al reiniciar el proceso se
     * prueban otra vez.
     */
    private val rejectedEvents = ConcurrentHashMap<Long, Long>()
    private val rejectedPoints = ConcurrentHashMap<Long, Long>()

    /** El servidor no tomaba nada: hasta cuándo no se manda la cola (los SOS sí). */
    @Volatile
    private var pausedUntil = 0L

    /** Última purga (reloj monotónico): como mucho una cada [PURGE_EVERY_MS]. */
    @Volatile
    private var lastPurgeAt = 0L

    /** Envía todo lo pendiente. Lanza si quedó algo liviano sin enviar por un error. */
    suspend fun sendAll(): Int = mutex.withLock { sendLightLocked() } + sendPhotosIfFree()

    /**
     * Pide un envío sin esperarlo (al guardar un punto, un evento o una foto).
     * Corre aparte: quien lo pide (el ciclo del GPS, por ejemplo) no se frena
     * mientras sube la cola. Si ya hay un envío en curso, lo nuevo sale en ese
     * ciclo o en el siguiente.
     */
    fun requestSend() {
        appScope.launch {
            if (!mutex.tryLock()) return@launch
            val ok = try {
                sendLightLocked()
                true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Queda para el próximo ciclo o para WorkManager.
                false
            } finally {
                mutex.unlock()
            }
            if (ok) {
                try {
                    sendPhotosIfFree()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) { }
            }
        }
    }

    /**
     * Un evento urgente (SOS): sale solo, en un lote de un registro, sin
     * esperar el candado ni la cola. Un duplicado es preferible a demorarlo
     * (la deduplicación del servidor está pendiente en P-84).
     */
    suspend fun sendEventUrgent(event: EventEntity): Boolean {
        val asset = prefs.assetId()?.toLongOrNull() ?: return false
        if (IngestMapper.eventId(event.type) == null || event.awaitingFix) return false
        // Ya sale en un lote (o ya lo manda otro envío urgente).
        if (!inFlight.add(event.id)) return false
        return try {
            // Un lote pudo entregarlo entre que se leyó y que se tomó.
            if (eventDao.stillUnsynced(listOf(event.id)).isEmpty()) return true
            val resp = api.ingestPoints(listOf(event.toIngest(asset, batteryNow())))
            resp.errorBody()?.close()
            if (resp.isSuccessful) {
                DeliveryNotes.onDelivered(prefs, listOf(event))
                eventDao.markSynced(listOf(event.id))
                markOk()
            }
            resp.isSuccessful
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            scheduleRetry()
            false
        } catch (_: Exception) {
            false
        } finally {
            inFlight.remove(event.id)
        }
    }

    private suspend fun sendLightLocked(): Int {
        val asset = prefs.assetId()?.toLongOrNull() ?: return 0
        val current = prefs.authorizationSnapshot()?.id
        // Antes del envío: con un 400 fijo el ciclo termina en error y la
        // purga no correría nunca.
        val now = SystemClock.elapsedRealtime()
        if (lastPurgeAt == 0L || now - lastPurgeAt >= PURGE_EVERY_MS) {
            lastPurgeAt = now
            purge(current)
        }
        try {
            return sendLight(asset)
        } catch (e: IOException) {
            scheduleRetry()
            throw e
        } finally {
            runCatching { DataUsage.sample(prefs, current) }
        }
    }

    /** Fotos pendientes; si otro ciclo ya las está subiendo, no hace nada. */
    private suspend fun sendPhotosIfFree(): Int {
        val asset = prefs.assetId()?.toLongOrNull() ?: return 0
        if (!photoMutex.tryLock()) return 0
        return try {
            sendPhotos(asset)
        } finally {
            photoMutex.unlock()
            runCatching { DataUsage.sample(prefs, prefs.authorizationSnapshot()?.id) }
        }
    }

    /**
     * Posiciones: las enviadas de recorridos cerrados. Eventos: los enviados
     * de más de 7 días (son livianos y llevan notas y detalle que `/ingest`
     * todavía no recibe, P-84). Fotos: las filas ya subidas de recorridos
     * cerrados (el archivo se borró con el 200).
     */
    private suspend fun purge(current: String?) {
        locationDao.purgeSyncedOutside(current)
        attachmentDao.purgeUploadedOutside(current)
        val weekAgo = System.currentTimeMillis() - 7 * 86_400_000L
        locationDao.purgeSynced(weekAgo)
        eventDao.purgeSynced(weekAgo)
        deleteOrphanPhotos()
        deleteSharedMap(current)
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
     * Archivos de foto sin fila pendiente (un borrado que falló después de un
     * 200): ya se entregaron, no tienen que quedar en el teléfono. Solo los de
     * más de [ORPHAN_MIN_AGE_MS]: una foto recién comprimida existe en disco
     * un momento antes de tener su fila.
     */
    private suspend fun deleteOrphanPhotos() {
        val dir = File(context.filesDir, PHOTO_DIR)
        val cutoff = System.currentTimeMillis() - ORPHAN_MIN_AGE_MS
        val old = withContext(Dispatchers.IO) {
            dir.listFiles()?.filter { it.lastModified() < cutoff }
        }.orEmpty()
        if (old.isEmpty()) return
        val pending = attachmentDao.getUnuploaded(Int.MAX_VALUE).map { it.localPath }.toSet()
        withContext(Dispatchers.IO) {
            old.filter { it.absolutePath !in pending }.forEach { it.delete() }
        }
    }

    /** Ids en cuarentena todavía vigente (como mucho [MAX_SKIP], límite de SQLite). */
    private fun activeSkip(map: ConcurrentHashMap<Long, Long>): List<Long> {
        val now = SystemClock.elapsedRealtime()
        map.entries.removeIf { it.value <= now }
        return map.keys.take(MAX_SKIP)
    }

    /** Lo que va pasando en un ciclo del envío liviano. */
    private class Cycle {
        var failsInARow = 0
        var anySuccess = false
        /** El servidor no está tomando nada: no se insiste en este ciclo. */
        var aborted = false
        /** Registros que fallaron solos, con su código HTTP. */
        val failed = mutableListOf<Pair<Item, Int>>()
        fun failedEventIds() = failed.mapNotNull { (it.first as? Item.Event)?.row?.id }
        fun failedPointIds() = failed.mapNotNull { (it.first as? Item.Point)?.row?.id }
    }

    /**
     * SOS primero, en su propio lote; después eventos y posiciones. Un
     * registro que el servidor no toma no frena a los demás: se lo aísla
     * ([sendSplitting]) y queda en el teléfono. Lanza al final si algo quedó
     * sin salir por un error.
     */
    private suspend fun sendLight(asset: Long): Int {
        val cycle = Cycle()
        var sent = 0
        try {
            sent += sendPendingSos(asset, cycle)
            // Una falla del lote de SOS no corta el resto del ciclo.
            cycle.aborted = false
            cycle.failsInARow = 0
            if (SystemClock.elapsedRealtime() < pausedUntil) throw IllegalStateException("Ingesta en pausa por errores del servidor")
            sent += sendBatches(asset, cycle)
        } finally {
            quarantineFailed(cycle)
        }
        if (cycle.aborted) {
            pausedUntil = SystemClock.elapsedRealtime() + RETRY_DELAY_MS
            throw IllegalStateException("Ingesta: el servidor no toma los registros")
        }
        if (cycle.failed.isNotEmpty()) {
            throw IllegalStateException("Ingesta: ${cycle.failed.size} registros sin tomar")
        }
        return sent
    }

    /**
     * Los que fallaron solos esperan antes de volver a probarse. Con un error
     * del servidor (5xx, 413) solo si en el mismo ciclo tomó otros: si no
     * tomó nada, el problema no es del registro. Un SOS espera poco.
     */
    private fun quarantineFailed(cycle: Cycle) {
        val now = SystemClock.elapsedRealtime()
        for ((item, code) in cycle.failed) {
            if (code != 400 && !cycle.anySuccess) continue
            when (item) {
                is Item.Event -> rejectedEvents[item.row.id] = now +
                    if (item.row.type == EventType.SOS.code) SOS_QUARANTINE_MS else REJECT_QUARANTINE_MS
                is Item.Point -> rejectedPoints[item.row.id] = now + REJECT_QUARANTINE_MS
            }
        }
        if (cycle.failed.isNotEmpty()) {
            android.util.Log.e(TAG, "/ingest no tomó ${cycle.failed.size} registros (HTTP " +
                "${cycle.failed.map { it.second }.distinct()}): quedan en el teléfono")
        }
    }

    private suspend fun sendPendingSos(asset: Long, cycle: Cycle): Int {
        val skip = activeSkip(rejectedEvents).toSet()
        val claimed = eventDao.getUnsyncedSos(MAX_EVENTS).filter { it.id !in skip && inFlight.add(it.id) }
        if (claimed.isEmpty()) return 0
        try {
            val still = eventDao.stillUnsynced(claimed.map { it.id }).toSet()
            val bat = batteryNow()
            val items = claimed.filter { it.id in still }.map { Item.Event(it, it.timestamp, it.toIngest(asset, bat)) }
            return if (items.isEmpty()) 0 else sendSplitting(items, cycle)
        } finally {
            inFlight.removeAll(claimed.map { it.id }.toSet())
        }
    }

    /** Eventos y posiciones juntos, por hora, en lotes. */
    private suspend fun sendBatches(asset: Long, cycle: Cycle): Int {
        var sent = 0
        while (!cycle.aborted) {
            val skipEvents = (activeSkip(rejectedEvents) + cycle.failedEventIds()).distinct().take(MAX_SKIP)
            val skipPoints = (activeSkip(rejectedPoints) + cycle.failedPointIds()).distinct().take(MAX_SKIP)
            val claimed = (if (skipEvents.isEmpty()) eventDao.getUnsynced(MAX_EVENTS)
                else eventDao.getUnsyncedExcept(skipEvents, MAX_EVENTS))
                .filter { IngestMapper.eventId(it.type) != null }
                // Cada evento se "toma" para este lote; uno que ya está saliendo
                // por el envío urgente se saltea (sin esto salía dos veces).
                .filter { inFlight.add(it.id) }
            try {
                // Con el evento ya tomado, se confirma que siga sin enviar: el
                // urgente pudo terminar entre la lectura y la toma.
                val stillPending = eventDao.stillUnsynced(claimed.map { it.id }).toSet()
                val events = claimed.filter { it.id in stillPending }
                val pointRows = if (skipPoints.isEmpty()) locationDao.getUnsynced(MAX_POINTS)
                    else locationDao.getUnsyncedExcept(skipPoints, MAX_POINTS)
                if (events.isEmpty() && pointRows.isEmpty()) break

                val bat = batteryNow()
                val batch = buildList {
                    events.forEach { add(Item.Event(it, it.timestamp, it.toIngest(asset, bat))) }
                    pointRows.forEach { add(Item.Point(it, it.timestamp, it.toIngest(asset))) }
                }.sortedBy { it.time }
                sent += sendSplitting(batch, cycle)
                if (claimed.size < MAX_EVENTS && pointRows.size < MAX_POINTS) break
            } finally {
                inFlight.removeAll(claimed.map { it.id }.toSet())
            }
        }
        return sent
    }

    /**
     * Manda [items] en un lote. Si el servidor no lo toma, lo parte a la
     * mitad hasta aislar el registro que falla: el resto sale igual. Si no
     * toma nada ([MAX_FAILS_IN_A_ROW] rechazos seguidos), corta el ciclo. Un
     * corte de conexión (IOException), un 401 o un 403 salen como excepción.
     */
    private suspend fun sendSplitting(items: List<Item>, cycle: Cycle): Int {
        if (cycle.aborted) return 0
        val code = post(items)
        if (code == HTTP_OK) {
            onLightAccepted(items)
            cycle.failsInARow = 0
            cycle.anySuccess = true
            return items.size
        }
        checkAuth(code)
        cycle.failsInARow++
        if (items.size == 1) cycle.failed += items[0] to code
        if (code !in SPLIT_CODES || cycle.failsInARow >= MAX_FAILS_IN_A_ROW) {
            cycle.aborted = true
            return 0
        }
        if (items.size == 1) return 0
        val mid = items.size / 2
        return sendSplitting(items.subList(0, mid), cycle) + sendSplitting(items.subList(mid, items.size), cycle)
    }

    /** Código HTTP del lote, o [CODE_UNREADABLE] si la respuesta no se entiende. */
    private suspend fun post(items: List<Item>): Int = try {
        val response = api.ingestPoints(items.map { it.record })
        if (response.isSuccessful) {
            val received = response.body()?.received
            if (received != null && received < items.size) {
                android.util.Log.e(TAG, "/ingest respondió 200 con received=$received de ${items.size}")
            }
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

    private suspend fun onLightAccepted(items: List<Item>) {
        val events = items.filterIsInstance<Item.Event>().map { it.row }
        if (events.isNotEmpty()) {
            DeliveryNotes.onDelivered(prefs, events)
            eventDao.markSynced(events.map { it.id })
        }
        val points = items.filterIsInstance<Item.Point>().map { it.row.id }
        if (points.isNotEmpty()) locationDao.markSynced(points)
        markOk()
    }

    /**
     * Cada foto en su lote de un registro, de a una para no tener varias
     * en memoria. Con un error, la foto espera ([photoBackoffMs]) y se sigue
     * con la próxima; un corte de conexión termina la tanda (vuelve en el
     * próximo ciclo, sin el reintento de 15 s, que es para lo liviano).
     */
    private suspend fun sendPhotos(asset: Long): Int {
        var sent = 0
        val now = SystemClock.elapsedRealtime()
        // Las que están en espera se saltean en la consulta: no ocupan el
        // lugar de las que sí pueden salir.
        val waiting = photoBackoff.filterValues { it.first > now }.keys.take(MAX_SKIP)
        val rows = if (waiting.isEmpty()) attachmentDao.getUnuploaded(MAX_PHOTOS_PER_CYCLE)
            else attachmentDao.getUnuploadedExcept(waiting, MAX_PHOTOS_PER_CYCLE)
        for (row in rows) {
            val record = buildPhoto(asset, row) ?: continue
            val response = try {
                api.ingestPoints(listOf(record))
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                photoFailed(row.id)
                break
            } catch (e: Exception) {
                // Respuesta que no se entiende: no prueba que la foto se guardó.
                android.util.Log.e(TAG, "/ingest: respuesta ilegible para la foto ${row.id}", e)
                photoFailed(row.id)
                continue
            }
            val code = response.code()
            // `received` es el control de que el servidor tomó el registro.
            val received = if (response.isSuccessful) response.body()?.received else null
            response.errorBody()?.close()
            if (response.isSuccessful && received != null && received >= 1) {
                onPhotoAccepted(row)
                sent++
                continue
            }
            checkAuth(code)
            android.util.Log.e(TAG, "/ingest no tomó la foto ${row.id} (HTTP $code, received=$received): queda en el teléfono")
            photoFailed(row.id)
        }
        return sent
    }

    /**
     * Foto entregada: se borra el archivo y la fila queda como subida (la
     * lista de "Fotos de carga" la muestra hasta que se cierra el recorrido).
     */
    private suspend fun onPhotoAccepted(row: AttachmentEntity) {
        // Primero la fila: si el proceso muere en el medio, el archivo que sobra
        // lo borra la limpieza de huérfanas y el historial queda bien.
        attachmentDao.markUploaded(row.id, "")
        withContext(Dispatchers.IO) { File(row.localPath).delete() }
        photoBackoff.remove(row.id)
        markOk()
    }

    private fun photoFailed(id: Long) {
        val previous = photoBackoff[id]?.second ?: 0L
        val wait = if (previous == 0L) PHOTO_BACKOFF_START_MS else (previous * 2).coerceAtMost(PHOTO_BACKOFF_MAX_MS)
        photoBackoff[id] = (SystemClock.elapsedRealtime() + wait) to wait
    }

    /**
     * Registro de una foto. Sin archivo, la fila no se va a poder enviar
     * nunca: se borra. Sin posición conocida (0,0 local) va con la última
     * guardada; si no hay ninguna, espera al próximo ciclo.
     */
    private suspend fun buildPhoto(asset: Long, row: AttachmentEntity): IngestPoint? {
        val file = File(row.localPath)
        if (!withContext(Dispatchers.IO) { file.exists() }) {
            android.util.Log.e(TAG, "Foto ${row.id} sin archivo: se descarta")
            attachmentDao.deleteByIds(listOf(row.id))
            return null
        }
        // Un error de lectura (pasajero) no es "sin archivo": se saltea esta vez.
        val bytes = try {
            withContext(Dispatchers.IO) { file.readBytes() }
        } catch (e: IOException) {
            photoFailed(row.id)
            return null
        }
        val known = !(row.latitude == 0.0 && row.longitude == 0.0)
        val position = if (known) row.latitude to row.longitude
            else locationDao.getMostRecent()?.let { it.latitude to it.longitude }
            ?: run {
                // Espera fija: apenas haya una posición tiene que poder salir.
                photoBackoff[row.id] = (SystemClock.elapsedRealtime() + PHOTO_BACKOFF_START_MS) to 0L
                return null
            }
        return IngestMapper.photo(
            assetId = asset,
            type = row.type,
            timeMs = row.timestamp,
            latitude = position.first,
            longitude = position.second,
            batteryPct = batteryNow(),
            jpeg = bytes
        )
    }

    /**
     * Timeout o corte con red disponible: un nuevo intento en [RETRY_DELAY_MS],
     * mientras quede algo pendiente. Sin red no se insiste: el envío vuelve
     * con el próximo punto o con WorkManager. Con el teléfono en reposo
     * profundo (Doze) el reintento puede demorarse: es un intento extra,
     * no reemplaza a WorkManager.
     */
    @Synchronized
    private fun scheduleRetry() {
        if (retryJob?.isActive == true) return
        retryJob = appScope.launch {
            var attempts = 0
            while (attempts < MAX_RETRIES) {
                delay(RETRY_DELAY_MS)
                attempts++
                if (!networkUtil.isOnline()) return@launch
                val ok = try {
                    mutex.withLock { retryLight() }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // 400, 401, 403 o error del servidor: lo retoma el ciclo normal.
                    true
                }
                if (ok) return@launch
            }
        }
    }

    /** Reintento del envío liviano: true si salió; false si hay que volver a probar. */
    private suspend fun retryLight(): Boolean {
        val asset = prefs.assetId()?.toLongOrNull() ?: return true
        return try {
            sendLight(asset)
            true
        } catch (e: IOException) {
            false
        } finally {
            runCatching { DataUsage.sample(prefs, prefs.authorizationSnapshot()?.id) }
        }
    }

    @Volatile
    private var lastOkWrittenAt = 0L

    /** Anota el último 200 para las métricas, como mucho una vez cada 30 s. */
    private suspend fun markOk() {
        val now = System.currentTimeMillis()
        if (now - lastOkWrittenAt < 30_000L) return
        lastOkWrittenAt = now
        prefs.setLastIngestOkAt(now)
    }

    private fun batteryNow(): Int? = BatteryUtil.getLevel(context).takeIf { it >= 0 }

    /**
     * Evento con la velocidad y el rumbo de la posición GPS más cercana en el
     * tiempo (hasta [EVENT_FIX_WINDOW_MS] antes o después).
     */
    private suspend fun EventEntity.toIngest(asset: Long, bat: Int?): IngestPoint {
        val fix = locationDao.getNearestFix(timestamp, EVENT_FIX_WINDOW_MS)
        return IngestMapper.event(
            assetId = asset,
            eventId = IngestMapper.eventId(type) ?: IngestMapper.EVENT_POSITION,
            timeMs = timestamp,
            latitude = latitude,
            longitude = longitude,
            batteryPct = bat,
            speedMs = fix?.speed,
            headingDeg = fix?.heading
        )
    }

    private fun LocationEntity.toIngest(asset: Long) = if (isHeartbeat) IngestMapper.heartbeat(
        assetId = asset,
        sentAtMs = timestamp,
        latitude = latitude,
        longitude = longitude,
        batteryPct = battery
    ) else IngestMapper.position(
        assetId = asset,
        fixTimeMs = timestamp,
        latitude = latitude,
        longitude = longitude,
        speedMs = speed,
        headingDeg = heading,
        batteryPct = battery
    )

    private sealed class Item(val time: Long, val record: IngestPoint) {
        class Event(val row: EventEntity, time: Long, record: IngestPoint) : Item(time, record)
        class Point(val row: LocationEntity, time: Long, record: IngestPoint) : Item(time, record)
    }

    companion object {
        private const val TAG = "IngestSender"
        /** Carpeta de las fotos pendientes (la misma de AttachmentRepository). */
        private const val PHOTO_DIR = "cargo_photos"
        /** Carpeta de la caché con lo que se comparte (la misma de MapScreen). */
        private const val SHARED_DIR = "shared"
        private const val SHARED_MIN_AGE_MS = 15 * 60_000L
        // Topes del lote liviano: con más pendiente, el siguiente sale enseguida.
        const val MAX_EVENTS = 200
        const val MAX_POINTS = 500
        /** Fotos por ciclo (cada una en su pedido). */
        const val MAX_PHOTOS_PER_CYCLE = 5
        /** Espera de una foto que falló: 1 min, después el doble, hasta 1 h. */
        const val PHOTO_BACKOFF_START_MS = 60_000L
        const val PHOTO_BACKOFF_MAX_MS = 3_600_000L
        /** Ventana para tomar velocidad y rumbo de un evento. */
        const val EVENT_FIX_WINDOW_MS = 60_000L
        const val RETRY_DELAY_MS = 15_000L
        const val MAX_RETRIES = 40
        /** Registros rechazados con 400: no se vuelven a probar por 10 min. */
        const val REJECT_QUARANTINE_MS = 10 * 60_000L
        /** Un SOS rechazado se vuelve a probar al minuto. */
        const val SOS_QUARANTINE_MS = 60_000L
        private const val HTTP_OK = 200
        private const val CODE_UNREADABLE = -1
        /** El problema puede ser de un registro o del tamaño: vale partir el lote. */
        private val SPLIT_CODES = setOf(400, 413, 422, 500)
        /**
         * Rechazos seguidos antes de cortar: aislar un registro en un lote de
         * 700 lleva 11, más un margen.
         */
        const val MAX_FAILS_IN_A_ROW = 14
        /** Ids salteados por consulta (SQLite admite hasta 999 parámetros). */
        const val MAX_SKIP = 900
        const val PURGE_EVERY_MS = 5 * 60_000L
        /** Antigüedad mínima de un archivo de foto para tomarlo como huérfano. */
        const val ORPHAN_MIN_AGE_MS = 60 * 60_000L
    }
}
