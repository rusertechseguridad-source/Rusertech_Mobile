package com.rusertech.mobile.data.local.db

import androidx.room.Database
import androidx.room.RoomDatabase

// version = 2: incluye AttachmentEntity (fotos de carga, Sección 29) desde el inicio.
// version = 3: tripId en pending_locations y tracking_events (Modo Viaje).
// version = 4: awaitingFix en tracking_events (eventos encolados hasta el
//              primer fix de GPS — nunca enviar un evento con lat/lng 0,0).
// version = 5: tripId en pending_attachments (FIX-9 — la foto se vincula al
//              viaje activo al momento de sacarla).
// version = 6: isHeartbeat y fixAgeSeconds en pending_locations (heartbeat
//              de presencia: punto sin fix nuevo con posición reutilizada).
// version = 7: plate, authorizationId y documentId en las tres colas, y
//              driverState en puntos y eventos (1.2.0: cada fila viaja con lo
//              vigente cuando se registró, R1).
// version = 8: `events` (cola de envío, tabla de Matías) y `config`; queueId en
//              las tres tablas anteriores, que pasan a ser las internas (mapa,
//              métricas e historial).
// version = 9: `held_events`, lo que quedó sin enviar de otro cliente.
// version = 10: mismo esquema; los eventID guardados pasan a la numeración CERSAT.
@Database(
    entities = [LocationEntity::class, EventEntity::class, AttachmentEntity::class, QueueEntity::class, ConfigEntity::class, HeldEntity::class],
    version = 10,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun locationDao(): LocationDao
    abstract fun eventDao(): EventDao
    abstract fun attachmentDao(): AttachmentDao
    abstract fun queueDao(): QueueDao
    abstract fun configDao(): ConfigDao
    abstract fun heldDao(): HeldDao
}
