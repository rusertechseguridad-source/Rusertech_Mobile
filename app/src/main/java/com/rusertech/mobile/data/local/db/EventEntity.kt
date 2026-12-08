package com.rusertech.mobile.data.local.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "tracking_events",
    indices = [
        Index(value = ["isSynced", "timestamp"]),
        Index(value = ["timestamp"])
    ]
)
data class EventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val type: String,              // EventType.code (MOB_SOS, MOB_CHKPT, etc.)
    val latitude: Double,
    val longitude: Double,
    val timestamp: Long,
    val notes: String = "",
    val metadataJson: String = "{}",
    val tripId: String? = null,
    val isSynced: Boolean = false,
    // true = el evento se creó SIN ninguna posición disponible y espera el
    // primer fix de GPS para completar sus coordenadas. Mientras esté en true,
    // el sync NO lo envía (jamás mandar un evento con lat/lng 0,0).
    val awaitingFix: Boolean = false,
    // 1.2.0: patente y autorización vigentes al guardar la fila (R1). El
    // payload usa estas y no las de la identidad al momento de enviar.
    val plate: String? = null,
    val authorizationId: String? = null,
    // DNI del conductor al guardar la fila (no el del que esté activado al enviar).
    val documentId: String? = null,
    // Estado operativo declarado al guardar la fila (DriverState).
    val driverState: String? = null
)
