package com.rusertech.mobile.data.local.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "pending_locations",
    indices = [Index(value = ["isSynced", "timestamp"]), Index(value = ["timestamp"]), Index(value = ["queueId"])]
)
data class LocationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val latitude: Double,
    val longitude: Double,
    val accuracy: Float,
    val speed: Float,
    val heading: Float,
    val altitude: Double,
    val battery: Int,
    val timestamp: Long,
    val tripId: String? = null,
    val isSynced: Boolean = false,
    // Heartbeat de presencia: punto emitido sin fix nuevo, con la última
    // posición conocida. En el payload viaja como Meta.heartbeat +
    // staleLocation/staleAgeSeconds (mismo patrón que los eventos sin fix).
    val isHeartbeat: Boolean = false,
    // Antigüedad del fix reutilizado al momento de emitir el heartbeat.
    val fixAgeSeconds: Long? = null,
    // 1.2.0: patente y autorización vigentes al guardar la fila (R1). El
    // payload usa estas y no las de la identidad al momento de enviar.
    val plate: String? = null,
    val authorizationId: String? = null,
    // DNI del conductor al guardar la fila (no el del que esté activado al enviar).
    val documentId: String? = null,
    // Estado operativo declarado al guardar la fila (DriverState).
    val driverState: String? = null,
    // Fila de la cola `events` que lleva este registro al servidor. Al
    // confirmarse el envío esa fila se borra y esta queda como enviada.
    val queueId: Long? = null
) {
    /**
     * Instante del fix GPS de esta posición (ms UTC). En un punto normal es
     * [timestamp]. Un heartbeat lleva [timestamp] = hora de emisión y
     * reutiliza un fix anterior: su fix es [fixAgeSeconds] más viejo. Es la
     * base de la antigüedad que se informa como staleAgeSeconds.
     *
     * null en un heartbeat sin antigüedad conocida: su fix no es de
     * [timestamp] y no se puede presentar como reciente.
     */
    fun fixTimeMs(): Long? = when {
        !isHeartbeat -> timestamp
        fixAgeSeconds != null -> timestamp - fixAgeSeconds * 1000
        else -> null
    }
}
