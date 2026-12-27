package com.rusertech.mobile.data.repository

import com.rusertech.mobile.data.local.prefs.UserPreferences
import kotlinx.coroutines.CancellationException

/**
 * P-34: lo que se anota cuando un lote con eventos sale con 200
 * ([IngestSender]).
 */
internal object DeliveryNotes {
    /**
     * [createdAt]: hora de creación de los eventos entregados (ms);
     * [noticeable], los que pueden mostrar "salió con demora". Borra la
     * marca de clave rechazada y anota una entrega atrasada. Corre
     * justo antes de marcar los eventos como enviados y nunca lanza: si
     * falla, el envío sigue contando como exitoso y los eventos se marcan
     * igual.
     */
    suspend fun onDelivered(prefs: UserPreferences, createdAt: List<Long>, noticeable: List<Long> = createdAt) {
        if (createdAt.isEmpty()) return
        try {
            prefs.setEventSyncAuthFailed(false)
            noteLateDelivery(prefs, noticeable)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("DeliveryNotes", "No se pudo anotar el estado del envío (P-34)", e)
        }
    }

    /**
     * Marca la entrega atrasada que prueba que el sistema cerró la app con
     * algo pendiente. Se marca solo si, a la vez:
     * - un evento enviado se creó antes de que arrancara este proceso y tiene
     *   más de [EventRepository.UNSENT_STUCK_MS];
     * - el proceso tiene menos de [EventRepository.LATE_DELIVERY_PROCESS_WINDOW_MS]:
     *   el envío salió apenas arrancó, no cuando volvió la red más tarde;
     * - la app está en pantalla: la abrió el conductor. Si el proceso lo
     *   arrancó el sistema en segundo plano (WorkManager con el inicio
     *   automático activo, o el servicio reiniciado), el ajuste funciona.
     */
    private suspend fun noteLateDelivery(prefs: UserPreferences, createdAt: List<Long>) {
        val now = System.currentTimeMillis()
        val processAgeMs = android.os.SystemClock.elapsedRealtime() -
            android.os.Process.getStartElapsedRealtime()
        if (processAgeMs > EventRepository.LATE_DELIVERY_PROCESS_WINDOW_MS) return
        val processStartedAt = now - processAgeMs
        if (createdAt.none { it < processStartedAt && now - it > EventRepository.UNSENT_STUCK_MS }) return
        val info = android.app.ActivityManager.RunningAppProcessInfo()
        android.app.ActivityManager.getMyMemoryState(info)
        if (info.importance > android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND) return
        prefs.setLateDeliveryAt(now)
    }
}
