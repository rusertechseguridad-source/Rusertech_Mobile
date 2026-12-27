package com.rusertech.mobile.data.local.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "pending_attachments",
    indices = [Index(value = ["isUploaded", "timestamp"]), Index(value = ["queueId"])]
)
data class AttachmentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    // Vacío desde la v8: el JPEG va en la cola (`events.photo`). Con ruta, es
    // una foto anterior que todavía no pasó a la cola.
    val localPath: String,
    val type: String,            // AttachmentType.code
    val notes: String = "",
    // 0.0/0.0 = posición desconocida al sacar la foto (sin fix ni historial).
    // Al subir, esas coordenadas NO se envían (el backend las guarda null).
    val latitude: Double,
    val longitude: Double,
    val timestamp: Long,
    // FIX-9: viaje activo al momento de la foto (null = fuera de un viaje).
    val tripId: String? = null,
    val isUploaded: Boolean = false,
    val remoteUrl: String? = null,
    // 1.2.0: patente y autorización vigentes al guardar la fila (R1). El
    // payload usa estas y no las de la identidad al momento de enviar.
    val plate: String? = null,
    val authorizationId: String? = null,
    // DNI del conductor al guardar la fila (no el del que esté activado al enviar).
    val documentId: String? = null,
    // Fila de la cola `events` que lleva este registro al servidor. Al
    // confirmarse el envío esa fila se borra y esta queda como enviada.
    val queueId: Long? = null
)
