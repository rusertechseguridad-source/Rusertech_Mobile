package com.rusertech.mobile.data.remote.sync

import android.content.Context
import android.util.Log
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.rusertech.mobile.data.local.prefs.UserPreferences
import com.rusertech.mobile.data.repository.EventRepository
import com.rusertech.mobile.data.repository.LocationRepository
import com.rusertech.mobile.data.repository.TripRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

@HiltWorker
class SyncWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val locationRepository: LocationRepository,
    private val eventRepository: EventRepository,
    private val tripRepository: TripRepository,
    private val deviceRepository: com.rusertech.mobile.data.repository.DeviceRepository,
    private val userPreferences: UserPreferences
) : CoroutineWorker(appContext, params) {
    companion object {
        private const val TAG = "SyncWorker"
        private const val MAX_EVENT_ROUNDS = 5
    }

    /** El trabajo único (un SOS diferido) insiste más que el periódico. */
    private fun retryOrFail(): Result {
        val maxAttempts =
            if (SyncScheduler.SYNC_NOW_WORK in tags) SyncScheduler.SYNC_NOW_MAX_ATTEMPTS else 5
        return if (runAttemptCount < maxAttempts) Result.retry() else Result.failure()
    }

    override suspend fun doWork(): Result {
        val identity = userPreferences.snapshot()
        if (identity == null) {
            // Dado de baja: no hay nada que enviar, pero lo viejo se borra igual.
            runCatching { eventRepository.purgeSent() }
            return Result.failure()
        }
        return try {
            // FIX-2: primero el cierre de viaje pendiente (si lo hay) — así los
            // puntos que siguen ya no llevan un tripId que debería estar cerrado.
            tripRepository.retryPendingTripClose(identity)
            // 1.2.0: cierre de autorización sin confirmar (no corta la cola).
            if (identity.deviceActivated) deviceRepository.retryPendingAuthClose()
            // Se repite mientras salgan eventos: incluye lo guardado durante
            // el envío anterior y una cola de más de un lote (tope de vueltas).
            var events = eventRepository.syncPending(identity)
            var rounds = 1
            while (events.getOrDefault(0) > 0 && rounds < MAX_EVENT_ROUNDS) {
                events = eventRepository.syncPending(identity)
                rounds++
            }
            val locations = locationRepository.syncPending(identity)
            val total = events.getOrDefault(0) + locations.getOrDefault(0)
            Log.i(TAG, "Sync ok — $total items")
            // Un evento guardado mientras este trabajo corría (KEEP no agenda
            // otro) o uno que no salió: se reintenta con backoff.
            val leftover = eventRepository.hasUnsentEvents()
            when {
                // Clave revocada: reintentar no sirve (403 ≠ 401).
                events.exceptionOrNull() is EventRepository.AccessRevokedException -> Result.failure()
                events.isFailure || locations.isFailure || leftover -> retryOrFail()
                else -> Result.success()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Sync error", e)
            retryOrFail()
        }
    }
}
