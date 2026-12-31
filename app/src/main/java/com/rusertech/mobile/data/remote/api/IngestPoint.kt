package com.rusertech.mobile.data.remote.api

import com.rusertech.mobile.data.local.db.QueueRow
import com.rusertech.mobile.domain.model.AttachmentType
import com.rusertech.mobile.domain.model.EventType
import com.rusertech.mobile.domain.model.LocationPoint
import com.rusertech.mobile.util.Evento
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt

/**
 * Un registro de `POST /ingest` del servidor propio (Swagger de Matías,
 * 10/12/2026). Se manda siempre en una lista (mínimo 1). Los campos null no
 * se envían. El orden de los campos es el del JSON: `posAge` va antes que
 * `eventID` (pedido de Matías, 31/12/2026).
 */
@Serializable
data class IngestPoint(
    /** assetID que devolvió `/activate` (entero; no cambia nunca). */
    @SerialName("assetID") val assetId: Long,
    /** UTC, ISO 8601, sin milisegundos: `2026-12-09T23:48:55Z`. */
    val datetime: String,
    /** Segundos desde la última posición, 0 a 255 ([IngestMapper.posAge]). */
    val posAge: Int? = null,
    /** Tipo de registro (entero), de la tabla de [Evento]. */
    val eventID: Int,
    /** Grados, 5 decimales. null = el teléfono nunca tuvo una posición. */
    val lat: Double? = null,
    val lon: Double? = null,
    /** km/h, entero. */
    val speed: Int? = null,
    /** Rumbo en grados, 0 a 359. Solo en movimiento: con `speed` 0 no se envía. */
    val course: Int? = null,
    /** Batería; signo según [IngestMapper.BATTERY_NEGATIVE]. */
    val bat: Int? = null,
    /**
     * Foto en base64 (JPEG), campo `photo`. Solo en los registros de foto
     * ([IngestMapper.PHOTO_IDS]); en el resto no se envía el campo.
     */
    val photo: String? = null,
    /** Nota y detalle del evento; sin texto no se envía el campo. */
    val message: String? = null
)

/**
 * Respuesta 200 de `/ingest`: `{"accepted": n, "elapsedMs": m}`. [accepted]
 * cuenta solo los registros nuevos: uno repetido no suma, porque el servidor
 * ya lo tiene. Por eso no decide si algo se entregó: lo decide el 200.
 */
@Serializable
data class IngestResponse(val accepted: Int? = null)

/**
 * Traduce lo que registra la app al formato de `/ingest`. Todo lo propio de
 * ese servidor vive acá: cambiar de servidor es cambiar este archivo.
 */
object IngestMapper {
    /**
     * eventID de cada evento de la app ([Evento]; tabla en
     * `docs/CONTRATO_SERVIDOR.md`). El registro de cada 30 s es siempre una
     * posición, haya o no una nueva: `posAge` dice de hace cuánto es. Un
     * evento sin número queda en Room sin enviarse.
     */
    val EVENT_IDS: Map<String, Int> = mapOf(
        EventType.SOS.code to Evento.EVENTO_PANICO,
        EventType.COMMUNICATION_REQUEST.code to Evento.EVENTO_SOLICITUD_CONTACTO,
        EventType.CHECKPOINT.code to Evento.EVENTO_CHECKPOINT,
        EventType.INCIDENT.code to Evento.EVENTO_INCIDENTE,
        EventType.VEHICLE_STOP.code to Evento.EVENTO_PARADA_NO_DECLARADA,
        EventType.STOP_AUTHORIZED.code to Evento.EVENTO_PARADA_AUTORIZADA,
        EventType.STOP_SANITARY.code to Evento.EVENTO_PARADA_SANITARIA,
        EventType.WAYPOINT.code to Evento.EVENTO_DESTINO_INTERMEDIO,
        EventType.RESUME.code to Evento.EVENTO_REANUDACION,
        EventType.LOW_BATTERY.code to Evento.EVENTO_BATERIA_TELEFONO_BAJA
    )

    fun eventId(code: String): Int? = EVENT_IDS[code]

    /**
     * eventID de una foto, según su tipo (15/12/2026). La foto viaja en
     * `photo` (JPEG en base64) con la posición donde se sacó.
     */
    val PHOTO_IDS: Map<String, Int> = mapOf(
        AttachmentType.CARGO_START.code to Evento.EVENTO_FOTO_INICIO_CARGA,
        AttachmentType.CARGO_END.code to Evento.EVENTO_FOTO_ENTREGA_CARGA,
        AttachmentType.INCIDENT.code to Evento.EVENTO_FOTO_INCIDENTE,
        AttachmentType.OTHER.code to Evento.EVENTO_FOTO_OTRA
    )

    /** Un tipo de foto desconocido viaja como "otra foto". */
    fun photoId(type: String): Int = PHOTO_IDS[type] ?: PHOTO_IDS.getValue(AttachmentType.OTHER.code)

    /** Tope de `posAge`; también significa "nunca hubo una posición". */
    const val POS_AGE_MAX = 255

    fun posAge(ageSeconds: Long?): Int = ageSeconds?.coerceIn(0, POS_AGE_MAX.toLong())?.toInt() ?: POS_AGE_MAX

    /** Fila de la cola → registro de `/ingest`. [jpeg]: solo en las fotos. */
    fun record(assetId: Long, row: QueueRow, jpeg: ByteArray? = null) = IngestPoint(
        assetId = assetId,
        datetime = isoSeconds(row.epoch * 1000),
        eventID = row.eventID,
        lat = row.lat,
        lon = row.lon,
        speed = row.speed,
        // Detenido no hay rumbo: el que informa el GPS es ruido.
        course = row.course.takeIf { (row.speed ?: 0) > 0 },
        bat = row.bat,
        photo = jpeg?.let { java.util.Base64.getEncoder().encodeToString(it) },
        posAge = row.posAge,
        message = row.message
    )

    /**
     * Batería en negativo, de 0 a -100 (pedido de Gustavo y Matías,
     * 12/12/2026), aunque el Swagger del servidor diga 0 a 100.
     */
    const val BATTERY_NEGATIVE = true

    fun isoSeconds(ms: Long): String = Instant.ofEpochMilli(ms).truncatedTo(ChronoUnit.SECONDS).toString()

    /** m/s → km/h entero; null si no se midió ([LocationPoint.SPEED_UNKNOWN]). */
    fun speedKmh(speedMs: Float): Int? =
        if (speedMs.isNaN() || speedMs < 0f) null else (speedMs * 3.6f).roundToInt()

    fun round5(v: Double): Double = Math.round(v * 100_000.0) / 100_000.0

    /** null si el rumbo no es válido; 360 se informa como 0. */
    fun course(headingDeg: Float): Int? {
        if (headingDeg.isNaN() || headingDeg < 0f) return null
        return headingDeg.roundToInt() % 360
    }

    /** null si no se conoce (la app guarda -1 o fuera de rango). */
    fun battery(pct: Int?): Int? {
        if (pct == null || pct !in 0..100) return null
        return if (BATTERY_NEGATIVE) -pct else pct
    }
}
