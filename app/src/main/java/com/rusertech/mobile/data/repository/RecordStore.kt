package com.rusertech.mobile.data.repository

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.room.withTransaction
import com.rusertech.mobile.data.local.db.AppDatabase
import com.rusertech.mobile.data.local.db.AttachmentEntity
import com.rusertech.mobile.data.local.db.ConfigEntity
import com.rusertech.mobile.data.local.db.EventEntity
import com.rusertech.mobile.data.local.db.LocationEntity
import com.rusertech.mobile.data.local.db.QueueCount
import com.rusertech.mobile.data.local.db.QueueEntity
import com.rusertech.mobile.data.remote.api.IngestMapper
import com.rusertech.mobile.util.Evento
import com.rusertech.mobile.util.eventSubtype
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Guarda cada registro en sus dos lugares, en una sola transacción:
 * - `events`, la cola de envío, que se vacía con cada 200;
 * - la tabla interna (posiciones, eventos o fotos), que alimenta el mapa, las
 *   métricas y el historial hasta cerrar el recorrido o 24 h.
 *
 * O quedan las dos filas o ninguna: no puede haber algo a la vista que nunca
 * salga, ni algo enviado que el teléfono siga dando por pendiente.
 */
@Singleton
class RecordStore @Inject constructor(private val db: AppDatabase) {

    /**
     * Registro de posición para el servidor. [recordTimeMs]: hora en que se
     * generó; la del fix es esa menos `posAge`. [trackId]: fila del recorrido
     * que ya guardó este mismo fix; se usa esa en lugar de duplicarla.
     */
    suspend fun saveLocation(
        row: LocationEntity, recordTimeMs: Long = row.timestamp, trackId: Long? = null
    ): Long = db.withTransaction {
        val queueId = db.queueDao().insert(
            QueueEntity(
                epoch = recordTimeMs / 1000,
                eventID = Evento.EVENTO_POSICION,
                // Sin antigüedad conocida, un fix nuevo es de ahora y uno repetido, viejo.
                posAge = if (row.isHeartbeat) IngestMapper.posAge(row.fixAgeSeconds) else IngestMapper.posAge(row.fixAgeSeconds ?: 0),
                lat = IngestMapper.round5(row.latitude),
                lon = IngestMapper.round5(row.longitude),
                // Sin una posición nueva no hay velocidad ni rumbo medibles.
                speed = if (row.isHeartbeat) null else IngestMapper.speedKmh(row.speed),
                course = if (row.isHeartbeat) null else IngestMapper.course(row.heading),
                bat = IngestMapper.battery(row.battery)
            )
        )
        if (trackId != null && db.locationDao().linkToQueue(trackId, queueId) > 0) trackId
        else db.locationDao().insert(row.copy(queueId = queueId))
    }

    /**
     * Punto del recorrido entre dos registros: queda solo en el teléfono, para
     * el mapa, las métricas y la velocidad de los eventos. No se envía.
     */
    suspend fun saveTrackPoint(row: LocationEntity): Long =
        db.locationDao().insert(row.copy(isSynced = true, queueId = null))

    /**
     * Registro de un teléfono que nunca tuvo una posición: solo a la cola, sin
     * `lat`/`lon`. No hay nada que mostrar en el mapa.
     */
    suspend fun savePresenceWithoutPosition(timeMs: Long, batteryPct: Int) {
        db.queueDao().insert(
            QueueEntity(
                epoch = timeMs / 1000, eventID = Evento.EVENTO_POSICION,
                posAge = IngestMapper.POS_AGE_MAX, lat = null, lon = null, speed = null, course = null,
                bat = IngestMapper.battery(batteryPct)
            )
        )
    }

    /**
     * [fixAgeSeconds]: antigüedad de la posición del evento (null = no se
     * conoce o no hay). Velocidad y rumbo, de la posición GPS más cercana.
     */
    suspend fun saveEvent(row: EventEntity, fixAgeSeconds: Long?, batteryPct: Int): EventEntity = db.withTransaction {
        val eventId = IngestMapper.eventId(row.type)
        if (eventId == null) android.util.Log.e(TAG, "Evento ${row.type} sin eventID: queda solo en el teléfono")
        val fix = db.locationDao().getNearestFix(row.timestamp, EVENT_FIX_WINDOW_MS)
        val queueId = eventId?.let {
            db.queueDao().insert(
                QueueEntity(
                    epoch = row.timestamp / 1000,
                    eventID = it,
                    posAge = IngestMapper.posAge(fixAgeSeconds),
                    lat = if (row.awaitingFix) null else IngestMapper.round5(row.latitude),
                    lon = if (row.awaitingFix) null else IngestMapper.round5(row.longitude),
                    speed = fix?.let { f -> IngestMapper.speedKmh(f.speed) },
                    course = fix?.let { f -> IngestMapper.course(f.heading) },
                    bat = IngestMapper.battery(batteryPct),
                    message = message(eventSubtype(row.metadataJson), row.notes)
                )
            )
        }
        val saved = row.copy(queueId = queueId)
        saved.copy(id = db.eventDao().insert(saved))
    }

    /** [latitude]/[longitude] null = sin ninguna posición conocida. */
    suspend fun savePhoto(
        row: AttachmentEntity, latitude: Double?, longitude: Double?,
        fixAgeSeconds: Long?, batteryPct: Int, jpeg: ByteArray
    ): Long = db.withTransaction {
        val queueId = db.queueDao().insert(photoRecord(row, latitude, longitude, fixAgeSeconds, batteryPct, jpeg))
        db.attachmentDao().insert(row.copy(localPath = "", queueId = queueId))
    }

    /** Foto de una versión anterior, guardada en un archivo: pasa a la cola. */
    suspend fun queueOldPhoto(row: AttachmentEntity, jpeg: ByteArray, afterPositionId: Long = 0): Unit = db.withTransaction {
        // Otro ciclo pudo encolarla mientras se leía el archivo.
        if (db.attachmentDao().countNotQueued(row.id) == 0) return@withTransaction
        val known = !(row.latitude == 0.0 && row.longitude == 0.0)
        val last = if (known) null else db.locationDao().getMostRecent(afterPositionId)
        val queueId = db.queueDao().insert(
            photoRecord(
                row, if (known) row.latitude else last?.latitude, if (known) row.longitude else last?.longitude,
                null, -1, jpeg
            )
        )
        db.attachmentDao().setQueued(row.id, queueId)
    }

    private fun photoRecord(
        row: AttachmentEntity, latitude: Double?, longitude: Double?,
        fixAgeSeconds: Long?, batteryPct: Int, jpeg: ByteArray
    ) = QueueEntity(
        epoch = row.timestamp / 1000,
        eventID = IngestMapper.photoId(row.type),
        posAge = IngestMapper.posAge(fixAgeSeconds),
        lat = latitude?.let { IngestMapper.round5(it) },
        lon = longitude?.let { IngestMapper.round5(it) },
        speed = null, course = null,
        bat = IngestMapper.battery(batteryPct),
        message = message(null, row.notes),
        photo = jpeg
    )

    /**
     * El servidor confirmó [queueIds] con un 200: salen de la cola (la foto
     * se borra ahí mismo) y las filas internas quedan como enviadas.
     */
    suspend fun delivered(queueIds: List<Long>) = db.withTransaction {
        for (ids in queueIds.chunked(MAX_SQL_IDS)) {
            db.queueDao().delete(ids)
            db.heldDao().deleteIds(ids)
            db.locationDao().markSynced(ids)
            db.eventDao().markSynced(ids)
            db.attachmentDao().markUploaded(ids)
        }
    }

    /**
     * Primer fix real: completa los eventos creados sin ninguna posición que
     * todavía no salieron, en el historial y en la cola. Uno que ya salió
     * queda "Sin ubicación": es lo que tiene el servidor. Devuelve los ids de
     * cola de los completados.
     */
    suspend fun resolveAwaitingFix(latitude: Double, longitude: Double): List<Long> = db.withTransaction {
        val rows = db.eventDao().getAwaitingFix().take(MAX_SQL_IDS)
        if (rows.isEmpty()) return@withTransaction emptyList()
        db.eventDao().resolveAwaitingFix(rows.map { it.id }, latitude, longitude)
        val queueIds = rows.mapNotNull { it.queueId }
        db.queueDao().fillPosition(queueIds, IngestMapper.round5(latitude), IngestMapper.round5(longitude), System.currentTimeMillis() / 1000)
        queueIds
    }

    /**
     * Borra lo ya enviado que no es del recorrido en curso ([current] = id de
     * la autorización abierta; null = ninguno) o tiene más de 24 h (Gustavo,
     * 26/12/2026). Lo que falta enviar no se borra nunca.
     */
    suspend fun purge(current: String?, nowMs: Long) = db.withTransaction {
        val dayAgo = nowMs - 24 * 3_600_000L
        db.eventDao().purgeSyncedOutside(current)
        db.eventDao().purgeSynced(dayAgo)
        db.locationDao().purgeSyncedOutside(current)
        db.locationDao().purgeSynced(dayAgo)
        db.attachmentDao().purgeUploadedOutside(current)
        db.attachmentDao().purgeUploaded(dayAgo)
    }

    /** De quién es la cola comparada con el teléfono activado hoy. */
    enum class QueueOwner { UNKNOWN, SAME, OTHER }

    suspend fun queueOwner(assetId: Long): QueueOwner {
        val saved = db.configDao().get(CONFIG_QUEUE_OWNER) ?: return QueueOwner.UNKNOWN
        return if (isOwner(saved, assetId)) QueueOwner.SAME else QueueOwner.OTHER
    }

    /**
     * Huella del dueño: `sal:SHA-256(sal:assetID)`. No el assetID cifrado: si
     * el Keystore perdiera su clave, lo pendiente del mismo cliente quedaría
     * retenido para siempre. Tampoco en claro, porque es una credencial.
     */
    private fun ownerMark(assetId: Long, salt: String = java.util.UUID.randomUUID().toString()): String =
        salt + ":" + java.security.MessageDigest.getInstance("SHA-256")
            .digest("$salt:$assetId".toByteArray()).joinToString("") { "%02x".format(it) }

    private fun isOwner(mark: String, assetId: Long): Boolean = ownerMark(assetId, mark.substringBefore(':')) == mark

    /**
     * La cola pasa a ser de [assetId]. Si era de otra activación, lo que
     * faltaba enviar se retiene en `held_events` y se borra de mapa, métricas e
     * historial: otro cliente no lo recibe ni lo ve. Lo que [assetId] tuviera
     * retenido de antes vuelve a la cola. Todo o nada, en una transacción.
     */
    suspend fun claimQueue(assetId: Long) {
        db.withTransaction {
            val previous = db.configDao().get(CONFIG_QUEUE_OWNER)
            if (previous != null && !isOwner(previous, assetId)) {
                val held = db.queueDao().count()
                db.heldDao().copyQueue(previous)
                db.heldDao().clearQueue()
                db.locationDao().deleteAll()
                db.eventDao().deleteAll()
                db.attachmentDao().deleteAll()
                android.util.Log.w(TAG, "Teléfono activado para otro cliente: $held registros sin enviar quedan retenidos")
            }
            for (owner in db.heldDao().owners().filter { isOwner(it, assetId) }) {
                db.heldDao().copyBack(owner)
                db.heldDao().delete(owner)
            }
            db.configDao().put(ConfigEntity(CONFIG_QUEUE_OWNER, ownerMark(assetId)))
        }
    }

    /** Lo que falta enviar, por clase. */
    fun observePending(): Flow<QueueCount> = db.queueDao().observeCount().distinctUntilChanged()

    companion object {
        private const val TAG = "RecordStore"
        /** Fila de `config`: huella del assetID dueño de lo que hay en `events`. */
        private const val CONFIG_QUEUE_OWNER = "queueOwner"
        /** Ventana para tomar velocidad y rumbo de un evento. */
        const val EVENT_FIX_WINDOW_MS = 60_000L
        /** Ids por consulta (SQLite admite hasta 999 parámetros). */
        const val MAX_SQL_IDS = 900

        /** Detalle y nota en un solo texto; null si no hay ninguno. */
        internal fun message(detail: String?, notes: String): String? =
            listOfNotNull(detail?.trim()?.ifEmpty { null }, notes.trim().ifEmpty { null })
                .joinToString(": ").ifEmpty { null }
    }
}
