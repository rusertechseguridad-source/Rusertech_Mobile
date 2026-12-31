package com.rusertech.mobile.di

import android.content.Context
import androidx.room.Room
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.rusertech.mobile.data.local.db.*
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(database: SupportSQLiteDatabase) {
        database.execSQL("ALTER TABLE pending_locations ADD COLUMN tripId TEXT")
        database.execSQL("ALTER TABLE tracking_events ADD COLUMN tripId TEXT")
    }
}

// Eventos encolados hasta el primer fix de GPS (corrección de eventos 0,0).
val MIGRATION_3_4 = object : Migration(3, 4) {
    override fun migrate(database: SupportSQLiteDatabase) {
        database.execSQL("ALTER TABLE tracking_events ADD COLUMN awaitingFix INTEGER NOT NULL DEFAULT 0")
    }
}

// FIX-9: la foto de carga se vincula al viaje activo al momento de sacarla.
val MIGRATION_4_5 = object : Migration(4, 5) {
    override fun migrate(database: SupportSQLiteDatabase) {
        database.execSQL("ALTER TABLE pending_attachments ADD COLUMN tripId TEXT")
    }
}

// Heartbeat de presencia: marca del punto y antigüedad del fix reutilizado,
// para que el payload lo declare en Meta al momento del envío.
val MIGRATION_5_6 = object : Migration(5, 6) {
    override fun migrate(database: SupportSQLiteDatabase) {
        database.execSQL("ALTER TABLE pending_locations ADD COLUMN isHeartbeat INTEGER NOT NULL DEFAULT 0")
        database.execSQL("ALTER TABLE pending_locations ADD COLUMN fixAgeSeconds INTEGER")
    }
}

val MIGRATION_6_7 = object : Migration(6, 7) {
    override fun migrate(database: SupportSQLiteDatabase) {
        for (table in listOf("pending_locations", "tracking_events", "pending_attachments")) {
            database.execSQL("ALTER TABLE $table ADD COLUMN plate TEXT")
            database.execSQL("ALTER TABLE $table ADD COLUMN authorizationId TEXT")
            database.execSQL("ALTER TABLE $table ADD COLUMN documentId TEXT")
        }
        database.execSQL("ALTER TABLE pending_locations ADD COLUMN driverState TEXT")
        database.execSQL("ALTER TABLE tracking_events ADD COLUMN driverState TEXT")
    }
}

/**
 * Números de evento que usaba la versión 8 de la base. Quedan fijos acá: los
 * actuales ([com.rusertech.mobile.util.Evento]) los pone [MIGRATION_9_10].
 */
private val EVENT_IDS_V8 = mapOf(
    "MOB_SOS" to 1, "MOB_COMM" to 2, "MOB_CHKPT" to 3, "MOB_INCIDENT" to 4, "MOB_STOP" to 5,
    "MOB_STOP_AUTH" to 6, "MOB_STOP_SANIT" to 7, "MOB_WAYPOINT" to 8, "MOB_RESUME" to 9, "MOB_LOWBAT" to 10
)

/**
 * Tablas `events` y `config`. Todo lo que estaba sin enviar pasa a `events`,
 * ya con el formato de envío; no se borra ninguna fila. Las fotos quedan en su
 * archivo: las pasa a la cola el primer ciclo de envío
 * (`IngestSender.adoptPhotos`), porque leer imágenes acá podría fallar a la
 * mitad y dejar la app sin abrir.
 *
 * El id de la cola se calcula (id de la fila + desplazamiento) para poder
 * anotar en cada fila cuál es la suya sin recorrerlas una por una.
 */
val MIGRATION_7_8 = object : Migration(7, 8) {
    override fun migrate(database: SupportSQLiteDatabase) {
        database.execSQL(
            "CREATE TABLE IF NOT EXISTS `events` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                "`epoch` INTEGER NOT NULL, `eventID` INTEGER NOT NULL, `posAge` INTEGER, `lat` REAL, `lon` REAL, " +
                "`speed` INTEGER, `course` INTEGER, `bat` INTEGER, `message` TEXT, `photo` BLOB)"
        )
        database.execSQL("CREATE TABLE IF NOT EXISTS `config` (`name` TEXT NOT NULL, `value` TEXT NOT NULL, PRIMARY KEY(`name`))")
        for (table in listOf("pending_locations", "tracking_events", "pending_attachments")) {
            database.execSQL("ALTER TABLE $table ADD COLUMN queueId INTEGER")
            database.execSQL("CREATE INDEX IF NOT EXISTS `index_${table}_queueId` ON `$table` (`queueId`)")
        }

        database.execSQL("UPDATE pending_locations SET queueId = id WHERE isSynced = 0")
        database.execSQL(
            "INSERT INTO events (id, epoch, eventID, posAge, lat, lon, speed, course, bat) " +
                "SELECT queueId, timestamp / 1000, CASE WHEN isHeartbeat = 1 THEN 11 ELSE 0 END, " +
                "CASE WHEN isHeartbeat = 0 THEN 0 ELSE MIN(255, MAX(0, IFNULL(fixAgeSeconds, 255))) END, " +
                "ROUND(latitude, 5), ROUND(longitude, 5), " +
                "CASE WHEN isHeartbeat = 0 THEN CAST(MAX(0, speed) * 3.6 + 0.5 AS INTEGER) END, " +
                "CASE WHEN isHeartbeat = 0 AND heading >= 0 THEN CAST(heading + 0.5 AS INTEGER) % 360 END, " +
                "CASE WHEN battery BETWEEN 0 AND 100 THEN -battery END " +
                "FROM pending_locations WHERE queueId IS NOT NULL"
        )
        val offset = database.query("SELECT IFNULL(MAX(id), 0) FROM pending_locations").use { it.moveToFirst(); it.getLong(0) }
        val eventId = EVENT_IDS_V8.entries
            .joinToString(" ", "CASE type ", " END") { "WHEN '${it.key}' THEN ${it.value}" }
        database.execSQL("UPDATE tracking_events SET queueId = id + $offset WHERE isSynced = 0 AND $eventId IS NOT NULL")
        database.execSQL(
            "INSERT INTO events (id, epoch, eventID, posAge, lat, lon, message) " +
                "SELECT queueId, timestamp / 1000, $eventId, CASE WHEN awaitingFix = 1 THEN 255 END, " +
                "CASE WHEN awaitingFix = 0 THEN ROUND(latitude, 5) END, " +
                "CASE WHEN awaitingFix = 0 THEN ROUND(longitude, 5) END, NULLIF(TRIM(notes), '') " +
                "FROM tracking_events WHERE queueId IS NOT NULL"
        )
    }
}

/** Tabla `held_events`: lo sin enviar de una activación anterior. */
val MIGRATION_8_9 = object : Migration(8, 9) {
    override fun migrate(database: SupportSQLiteDatabase) {
        database.execSQL(
            "CREATE TABLE IF NOT EXISTS `held_events` (`id` INTEGER NOT NULL, `epoch` INTEGER NOT NULL, " +
                "`eventID` INTEGER NOT NULL, `posAge` INTEGER, `lat` REAL, `lon` REAL, `speed` INTEGER, " +
                "`course` INTEGER, `bat` INTEGER, `message` TEXT, `photo` BLOB, `owner` TEXT NOT NULL, PRIMARY KEY(`id`))"
        )
    }
}

/**
 * Numeración CERSAT: lo que estaba en la cola con los números anteriores pasa a
 * los nuevos. Posición (0) y latido (11) → 1; SOS (1) → 2; el resto, al bloque
 * propio (103 checkpoint, 105 parada, 116 a 119 fotos...). Un solo CASE: ningún
 * registro se convierte dos veces.
 */
val MIGRATION_9_10 = object : Migration(9, 10) {
    override fun migrate(database: SupportSQLiteDatabase) {
        for (table in listOf("events", "held_events")) {
            database.execSQL(
                "UPDATE $table SET eventID = CASE WHEN eventID IN (0, 11) THEN 1 WHEN eventID = 1 THEN 2 " +
                    "WHEN eventID BETWEEN 2 AND 19 THEN eventID + 100 ELSE eventID END"
            )
        }
    }
}

@Module @InstallIn(SingletonComponent::class)
object DatabaseModule {
    @Provides @Singleton
    fun provideDatabase(@ApplicationContext ctx: Context): AppDatabase =
        Room.databaseBuilder(ctx, AppDatabase::class.java, "rusertech_db")
            .addMigrations(MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10)
            .build()

    @Provides fun provideLocationDao(db: AppDatabase): LocationDao = db.locationDao()
    @Provides fun provideEventDao(db: AppDatabase): EventDao = db.eventDao()
    @Provides fun provideAttachmentDao(db: AppDatabase): AttachmentDao = db.attachmentDao()
    @Provides fun provideQueueDao(db: AppDatabase): QueueDao = db.queueDao()
    @Provides fun provideConfigDao(db: AppDatabase): ConfigDao = db.configDao()
}
