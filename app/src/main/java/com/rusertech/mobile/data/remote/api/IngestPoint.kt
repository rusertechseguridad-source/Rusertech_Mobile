package com.rusertech.mobile.data.remote.api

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
    /** Grados, 5 decimales. */
    val lat: Double,
    val lon: Double,
    /** km/h, entero. */
    val speed: Int? = null,
    /** Rumbo en grados, 0 a 360. */
    val course: Int? = null,
    /** Batería; signo según [IngestMapper.BATTERY_NEGATIVE]. */
    val bat: Int? = null,
    /**
     * Foto en base64 (JPEG), campo `photo`. Solo en los registros de foto
     * ([IngestMapper.PHOTO_IDS]); en el resto no se envía el campo.
     */
    val photo: String? = null
)

/** Respuesta 200 de `/ingest`. */
@Serializable
data class IngestResponse(val received: Int? = null)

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

    /** Una foto: hora y posición de la toma, batería al enviar y el JPEG en base64. */
    fun photo(
        assetId: Long,
        type: String,
        timeMs: Long,
        latitude: Double,
        longitude: Double,
        batteryPct: Int?,
        jpeg: ByteArray
    ) = IngestPoint(
        assetId = assetId,
        datetime = isoSeconds(timeMs),
        eventID = photoId(type),
        lat = round5(latitude),
        lon = round5(longitude),
        bat = battery(batteryPct),
        photo = java.util.Base64.getEncoder().encodeToString(jpeg)
    )

    /**
     * Un evento: la posición donde ocurrió y la batería al momento del envío.
     * Velocidad y rumbo, de la posición GPS más cercana en el tiempo (el
     * evento no los guarda); sin una posición cercana, no se mandan.
     */
    fun event(
        assetId: Long,
        eventId: Int,
        timeMs: Long,
        latitude: Double,
        longitude: Double,
        batteryPct: Int?,
        speedMs: Float? = null,
        headingDeg: Float? = null
    ) = IngestPoint(
        assetId = assetId,
        datetime = isoSeconds(timeMs),
        eventID = eventId,
        lat = round5(latitude),
        lon = round5(longitude),
        speed = speedMs?.let { speedKmh(it) },
        course = headingDeg?.let { course(it) },
        bat = battery(batteryPct)
    )

    /**
     * Batería en negativo, de 0 a -100 (pedido de Gustavo y Matías,
     * 12/12/2026), aunque el Swagger del servidor diga 0 a 100.
     */
    const val BATTERY_NEGATIVE = true

    fun position(
        assetId: Long,
        fixTimeMs: Long,
        latitude: Double,
        longitude: Double,
        speedMs: Float,
        headingDeg: Float,
        batteryPct: Int?
    ) = IngestPoint(
        assetId = assetId,
        datetime = isoSeconds(fixTimeMs),
        eventID = EVENT_POSITION,
        lat = round5(latitude),
        lon = round5(longitude),
        speed = speedKmh(speedMs),
        course = course(headingDeg),
        bat = battery(batteryPct)
    )

    /** Latido con la última posición conocida, fechado a la hora del envío. */
    fun heartbeat(
        assetId: Long,
        sentAtMs: Long,
        latitude: Double,
        longitude: Double,
        batteryPct: Int?
    ) = IngestPoint(
        assetId = assetId,
        datetime = isoSeconds(sentAtMs),
        eventID = EVENT_HEARTBEAT,
        lat = round5(latitude),
        lon = round5(longitude),
        bat = battery(batteryPct)
    )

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
