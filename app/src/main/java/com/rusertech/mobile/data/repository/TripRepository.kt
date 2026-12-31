package com.rusertech.mobile.data.repository

import com.rusertech.mobile.data.local.prefs.UserPreferences
import com.rusertech.mobile.data.remote.api.HttpContract
import com.rusertech.mobile.data.remote.api.TripApi
import com.rusertech.mobile.domain.model.UserIdentity
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Cierre de viajes de 1.1.x. Es offline-tolerante: la pantalla se limpia ya (el
 * conductor terminó) y, si la red falla, el cierre queda en PENDING_TRIP_CLOSE y
 * SyncWorker lo reintenta. Los viajes nuevos los maneja [DeviceRepository].
 */
@Singleton
class TripRepository @Inject constructor(
    private val api: TripApi,
    private val userPreferences: UserPreferences
) {
    /** Limpia lo local primero; la confirmación del servidor puede llegar después. */
    suspend fun completeTrip(identity: UserIdentity, tripId: String) {
        userPreferences.clearActiveTrip()
        userPreferences.setDriverState(null)  // FIX-10: sin viaje no hay estado operativo

        val confirmed = tryCompleteOnServer(identity, tripId)
        if (!confirmed) {
            userPreferences.setPendingTripClose(tripId)
        }
    }

    /** Reintento del cierre pendiente; lo llama SyncWorker al inicio de cada ciclo. */
    suspend fun retryPendingTripClose(identity: UserIdentity) {
        val pending = userPreferences.pendingTripCloseSnapshot() ?: return
        if (tryCompleteOnServer(identity, pending)) {
            userPreferences.setPendingTripClose(null)
        }
    }

    /** true si el backend confirmó el cierre (2xx) o el viaje ya estaba cerrado (404/409). */
    private suspend fun tryCompleteOnServer(identity: UserIdentity, tripId: String): Boolean {
        return try {
            val response = api.completeTrip(identity.apiKeyHeader, tripId)
            // Leerlo también cierra el cuerpo.
            val errText = if (response.isSuccessful) null else response.errorBody()?.string()
            when {
                response.isSuccessful -> true
                // Ya cerrado o no existe. Un 404 sin el cuerpo de error del
                // contrato es una ruta que el servidor no tiene: se reintenta
                // en lugar de descartar el cierre.
                response.code() == 409 || HttpContract.isContract404(response.code(), errText) -> true
                else -> false
            }
        } catch (_: Exception) {
            false
        }
    }
}
