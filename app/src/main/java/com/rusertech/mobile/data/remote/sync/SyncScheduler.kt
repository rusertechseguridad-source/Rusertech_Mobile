package com.rusertech.mobile.data.remote.sync

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

/**
 * Sincronización única en cuanto haya red.
 *
 * El SyncWorker periódico se agenda al iniciar el seguimiento (puede no
 * existir si en esta sesión nunca se inició) y tarda hasta 15 min. Un evento
 * que quedó guardado sin enviar (sin señal, envío inmediato fallido, SOS
 * liberado por el fix único con el seguimiento detenido) agenda este trabajo:
 * WorkManager lo ejecuta apenas vuelve la conexión, si el sistema deja
 * arrancar la app. En MIUI con el autoinicio apagado, con el proceso muerto
 * corre recién cuando el conductor vuelve a abrir la app.
 */
object SyncScheduler {
    /** Nombre del trabajo único; el logout lo cancela junto con los periódicos. */
    const val SYNC_NOW_WORK = "rusertech_sync_now"

    /**
     * Intentos del trabajo único antes de rendirse. Con el backoff lineal
     * de [SYNC_NOW_BACKOFF_MIN] (3, 6, 9... 36 min) son 13 corridas en unas
     * 3 h 54 min, sin esperar nunca más de 36 min: un servidor que vuelve
     * no deja al SOS horas en cola, como pasaba con el exponencial.
     */
    const val SYNC_NOW_MAX_ATTEMPTS = 12

    /** Paso del backoff lineal del trabajo único, en minutos. */
    private const val SYNC_NOW_BACKOFF_MIN = 3L

    /**
     * @param urgent true para un SOS: reemplaza al trabajo pendiente, que
     *   puede estar en un backoff largo (horas) por fallas anteriores, y
     *   arranca de cero. Si había uno corriendo se cancela; el servidor
     *   descarta lo que se reenvíe.
     * @param delayMs espera antes de correr. Al guardar un evento común le da
     *   tiempo al timer de despacho: el trabajo es solo el respaldo por si el
     *   proceso muere.
     */
    fun enqueueSyncNow(context: Context, urgent: Boolean = false, delayMs: Long = 0L) {
        try {
            val request = OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(
                    Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
                )
                .setBackoffCriteria(BackoffPolicy.LINEAR, SYNC_NOW_BACKOFF_MIN, TimeUnit.MINUTES)
                .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                .addTag(SYNC_NOW_WORK)
                .build()
            // KEEP (lo que no es SOS): si ya hay uno esperando la red o
            // corriendo, ese alcanza: el SyncWorker vuelve a mirar la cola
            // hasta vaciarla, así que incluye lo guardado mientras corre.
            // Uno terminado no bloquea.
            val policy = if (urgent) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP
            WorkManager.getInstance(context).enqueueUniqueWork(SYNC_NOW_WORK, policy, request)
        } catch (e: Exception) {
            // Agendar es un respaldo: si falla, queda el periódico y el
            // reintento por pulsación.
            Log.w("SyncScheduler", "No se pudo agendar la sincronización única", e)
        }
    }
}
