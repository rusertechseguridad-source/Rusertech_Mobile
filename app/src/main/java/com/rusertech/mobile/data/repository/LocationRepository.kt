package com.rusertech.mobile.data.repository

import android.content.Context
import com.rusertech.mobile.data.local.db.LocationDao
import com.rusertech.mobile.data.local.db.LocationEntity
import com.rusertech.mobile.data.local.prefs.UserPreferences
import com.rusertech.mobile.domain.model.LocationPoint
import com.rusertech.mobile.domain.model.UserIdentity
import com.rusertech.mobile.util.BatteryUtil
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class LocationRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dao: LocationDao,
    private val store: RecordStore,
    private val prefs: UserPreferences,
    private val ingestSender: IngestSender
) {
    /**
     * Guarda siempre primero en el teléfono y después pide el envío, que
     * corre aparte: el ciclo del GPS no espera la subida.
     */
    suspend fun saveLocation(identity: UserIdentity, point: LocationPoint) {
        store.saveLocation(
            LocationEntity(
                latitude = point.latitude, longitude = point.longitude,
                accuracy = point.accuracy, speed = point.speed,
                heading = point.heading, altitude = point.altitude,
                battery = point.battery, timestamp = point.timestamp,
                tripId = point.tripId ?: identity.freeTripId,
                isHeartbeat = point.isHeartbeat, fixAgeSeconds = point.fixAgeSeconds,
                plate = identity.plate.ifBlank { null },
                authorizationId = identity.authorizationId,
                documentId = identity.documentId.ifBlank { null },
                driverState = prefs.driverStateSnapshot()
            )
        )
        ingestSender.requestSend()
    }

    /** Señal de presencia de un teléfono que nunca tuvo una posición. */
    suspend fun savePresenceWithoutPosition(timeMs: Long) {
        store.savePresenceWithoutPosition(timeMs, BatteryUtil.getLevel(context))
        ingestSender.requestSend()
    }

    /**
     * Última posición conocida en Room, sincronizada o no. La usa el
     * heartbeat cuando el servicio arranca sin fix y no tiene nada en
     * memoria que reportar.
     */
    suspend fun lastKnownPoint(): LocationEntity? = dao.getMostRecent(prefs.lastForeignPositionId())

    /** Envía todo lo pendiente ([IngestSender]). */
    suspend fun syncPending(identity: UserIdentity): Result<Int> = runCatching {
        if (identity.deviceActivated) ingestSender.sendAll() else 0
    }.onFailure { if (it is CancellationException) throw it }

    /** Ídem sin las fotos: para el latido con el teléfono dormido. */
    suspend fun sendNow(identity: UserIdentity) {
        if (identity.deviceActivated) ingestSender.sendQuick()
    }

    /**
     * Posiciones y latidos sin enviar, el mismo número que en Métricas. En
     * custodia suma los SOS: el total es el real y no los nombra.
     */
    fun getUnsyncedCount(): Flow<Int> = combine(store.observePending(), prefs.driverProfile) { c, profile ->
        if (profile == "custody") c.points + c.sos else c.points
    }
}
