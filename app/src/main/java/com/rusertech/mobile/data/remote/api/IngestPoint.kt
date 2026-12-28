package com.rusertech.mobile.data.remote.api

import com.rusertech.mobile.data.local.db.QueueRow
import com.rusertech.mobile.domain.model.AttachmentType
import com.rusertech.mobile.domain.model.EventType
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt

/**
 * Un registro de `POST /ingest` del servidor propio (Swagger de Matías,
 * 10/12/2026). Se manda siempre en una lista (mínimo 1). Los campos null no
 * se envían.
 */
@Serializable
data class IngestPoint(
    /** assetID que devolvió `/activate` (entero; no cambia nunca). */
    @SerialName("assetID") val assetId: Long,
    /** UTC, ISO 8601, sin milisegundos: `2026-12-09T23:48:55Z`. */
    val datetime: String,
    /** Tipo de registro (entero): [IngestMapper.EVENT_POSITION] para una posición. */
    val eventID: Int,
    /** Grados, 5 decimales. null = el teléfono nunca tuvo una posición. */
    val lat: Double? = null,
    val lon: Double? = null,
    /** km/h, entero. */
    val speed: Int? = null,
    /** Rumbo en grados, 0 a 359. */
    val course: Int? = null,
    /** Batería; signo según [IngestMapper.BATTERY_NEGATIVE]. */
    val bat: Int? = null,
    /**
     * Foto en base64 (JPEG), campo `photo`. Solo en los registros de foto
     * ([IngestMapper.PHOTO_IDS]); en el resto no se envía el campo.
     */
    val photo: String? = null,
    /** Segundos desde la última posición, 0 a 255 (ver [IngestMapper.SEND_POS_AGE]). */
    val posAge: Int? = null,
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
    /** Posición GPS nueva. */
    const val EVENT_POSITION = 0

    /**
     * Latido: el teléfono sigue activo pero no tiene un fix nuevo. Lleva la
     * última posición conocida y la hora del envío (no la del fix), para que
     * el servidor no la tome como una posición nueva.
     */
    const val EVENT_HEARTBEAT = 11

    /**
     * Tabla de eventID (entero, como lo define el servidor) que propuso
     * Rusertech el 10/12/2026; está en `docs/CONTRATO_SERVIDOR.md`. Un número
     * asignado no cambia de significado nunca: un evento nuevo toma el
     * siguiente libre. 12 a 15 quedan reservados para custodia (coacción, sin
     * respuesta, check-in, silencio). Un evento sin número queda en Room sin
     * enviarse.
     */
    val EVENT_IDS: Map<String, Int> = mapOf(
        EventType.SOS.code to 1,
        EventType.COMMUNICATION_REQUEST.code to 2,
        EventType.CHECKPOINT.code to 3,
        EventType.INCIDENT.code to 4,
        EventType.VEHICLE_STOP.code to 5,
        EventType.STOP_AUTHORIZED.code to 6,
        EventType.STOP_SANITARY.code to 7,
        EventType.WAYPOINT.code to 8,
        EventType.RESUME.code to 9,
        EventType.LOW_BATTERY.code to 10
    )

    fun eventId(code: String): Int? = EVENT_IDS[code]

    /**
     * eventID de una foto, según su tipo (15/12/2026). La foto viaja en
     * `photo` (JPEG en base64) con la posición donde se sacó.
     */
    val PHOTO_IDS: Map<String, Int> = mapOf(
        AttachmentType.CARGO_START.code to 16,
        AttachmentType.CARGO_END.code to 17,
        AttachmentType.INCIDENT.code to 18,
        AttachmentType.OTHER.code to 19
    )

    /** Un tipo de foto desconocido viaja como "otra foto". */
    fun photoId(type: String): Int = PHOTO_IDS[type] ?: PHOTO_IDS.getValue(AttachmentType.OTHER.code)

    /**
     * `posAge` ya se guarda en la cola, pero viaja recién cuando Matías
     * confirme que `/ingest` lo acepta: un campo desconocido podría hacer
     * rechazar el lote. Ahí se pone en true.
     */
    const val SEND_POS_AGE = false

    /** `message`: aceptado por `/ingest` desde el 28/12/2026. */
    const val SEND_MESSAGE = true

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
        course = row.course,
        bat = row.bat,
        photo = jpeg?.let { java.util.Base64.getEncoder().encodeToString(it) },
        posAge = if (SEND_POS_AGE) row.posAge else null,
        message = if (SEND_MESSAGE) row.message else null
    )

    /**
     * Batería en negativo, de 0 a -100 (pedido de Gustavo y Matías,
     * 12/12/2026), aunque el Swagger del servidor diga 0 a 100.
     */
    const val BATTERY_NEGATIVE = true

    fun isoSeconds(ms: Long): String = Instant.ofEpochMilli(ms).truncatedTo(ChronoUnit.SECONDS).toString()

    /** m/s → km/h entero; null si no es válida. */
    fun speedKmh(speedMs: Float): Int? =
        if (speedMs.isNaN()) null else (speedMs * 3.6f).roundToInt().coerceAtLeast(0)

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
