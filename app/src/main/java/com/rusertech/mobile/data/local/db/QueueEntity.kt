package com.rusertech.mobile.data.local.db

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Tabla `events`: la cola de envío, con las columnas que definió Matías
 * (26/12/2026) más `message`. Es temporal: cada fila es un registro de
 * `/ingest` ya armado y se borra cuando el servidor responde 200. Lo que la
 * app muestra (mapa, métricas, historial) vive en las tablas internas, que
 * guardan el id de su fila acá (`queueId`).
 */
@Entity(tableName = "events")
class QueueEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** Hora UTC en segundos (Unix). */
    val epoch: Long,
    val eventID: Int,
    /** Segundos desde la última posición GPS, con tope en 255; 255 = nunca hubo. */
    val posAge: Int?,
    /** null = sin ninguna posición conocida. */
    val lat: Double?,
    val lon: Double?,
    /** km/h. */
    val speed: Int?,
    /** Grados, 0 a 359. */
    val course: Int?,
    /** Batería en negativo, 0 a -100 (como se envía). */
    val bat: Int?,
    /** Nota y detalle del evento, en texto. */
    val message: String? = null,
    /** JPEG crudo, solo en los registros de foto. */
    val photo: ByteArray? = null
)

/**
 * Tabla `held_events`: lo que quedó sin enviar cuando el teléfono se activó
 * para otro cliente. Mismas columnas que `events`, con el mismo `id`. No se
 * manda a nadie: vuelve a la cola solo si el teléfono se activa otra vez con
 * el `assetID` que lo registró.
 */
@Entity(tableName = "held_events")
class HeldEntity(
    @PrimaryKey val id: Long,
    val epoch: Long,
    val eventID: Int,
    val posAge: Int?,
    val lat: Double?,
    val lon: Double?,
    val speed: Int?,
    val course: Int?,
    val bat: Int?,
    val message: String?,
    val photo: ByteArray?,
    /** Huella del assetID que lo registró (`RecordStore.ownerMark`). */
    val owner: String
)

/**
 * Tabla `config`: datos y constantes de la app (activationID, assetID,
 * token...). Las credenciales se guardan cifradas con el Android Keystore; el
 * dueño de la cola, como huella.
 */
@Entity(tableName = "config")
data class ConfigEntity(
    @PrimaryKey val name: String,
    val value: String
)
