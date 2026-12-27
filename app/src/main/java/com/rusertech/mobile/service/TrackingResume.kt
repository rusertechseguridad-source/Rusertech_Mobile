package com.rusertech.mobile.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import com.rusertech.mobile.MainActivity
import com.rusertech.mobile.R
import com.rusertech.mobile.data.local.prefs.UserPreferences
import com.rusertech.mobile.ui.common.PermissionHandler
import kotlinx.coroutines.CancellationException

/**
 * Retoma un seguimiento que estaba en curso cuando el proceso murió: reinicio
 * del teléfono, falta de memoria o cierre del fabricante. Lo usan
 * [BootReceiver], [HeartbeatReceiver] y el servicio recreado por el sistema.
 */
object TrackingResume {
    private const val TAG = "TrackingResume"
    private const val NOTIFICATION_ID = 1004
    private const val ALERT_CHANNEL_ID = "rusertech_resume_channel"
    private const val WAKELOCK_MS = 10_000L

    enum class Decision { NOTHING, START, ASK_DRIVER }

    /**
     * Un servicio de ubicación arrancado en segundo plano sin "Permitir todo
     * el tiempo" no recibe ningún fix (C1): aparenta seguir con cero datos.
     * En ese caso, o si no se pudo leer la intención, se le pide al conductor.
     */
    suspend fun decide(context: Context, prefs: UserPreferences): Decision = try {
        val identity = if (prefs.isTrackingSnapshot()) prefs.snapshot() else null
        when {
            identity == null -> Decision.NOTHING
            // 1.2.0: sin código canjeado no hay nada que reanudar.
            !identity.canTrack -> { prefs.setTracking(false); Decision.NOTHING }
            PermissionHandler.hasFineLocation(context) && PermissionHandler.hasBackgroundLocation(context) -> Decision.START
            else -> Decision.ASK_DRIVER
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e(TAG, "No se pudo leer si había un seguimiento en curso", e)
        Decision.ASK_DRIVER
    }

    /** Desde un receiver: arranca el servicio o le avisa al conductor. */
    suspend fun resume(context: Context, prefs: UserPreferences) {
        if (!TrackingService.canResume()) return
        // Sostiene el procesador hasta que el servicio tome el suyo.
        context.getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "rusertech:resume").acquire(WAKELOCK_MS)
        when (decide(context, prefs)) {
            Decision.NOTHING -> Unit
            Decision.ASK_DRIVER -> if (TrackingService.canResume()) askDriver(context, prefs)
            Decision.START -> {
                if (!TrackingService.canResume()) return
                try {
                    context.startForegroundService(
                        Intent(context, TrackingService::class.java).apply { action = TrackingService.ACTION_START }
                    )
                    Log.i(TAG, "Seguimiento retomado")
                } catch (e: RuntimeException) {
                    // Android 12+: arranque en segundo plano no permitido.
                    Log.w(TAG, "El sistema no dejó retomar el seguimiento", e)
                    askDriver(context, prefs)
                }
            }
        }
    }

    /**
     * Pide al conductor que reanude: al tocarla, la app pasa a pantalla. En
     * camión suena; en custodia es neutra y silenciosa (docs/PERFILES.md).
     */
    suspend fun askDriver(context: Context, prefs: UserPreferences) {
        val discreet = try {
            prefs.isCustodyProfile()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { true }
        val nm = context.getSystemService(NotificationManager::class.java)
        // Puede correr antes de que el servicio exista: crear un canal que ya
        // está no cambia nada.
        nm.createNotificationChannel(
            if (discreet) NotificationChannel(
                TrackingService.CHANNEL_ID, context.getString(R.string.service_channel_name), NotificationManager.IMPORTANCE_LOW
            ) else NotificationChannel(
                ALERT_CHANNEL_ID, context.getString(R.string.resume_channel_name), NotificationManager.IMPORTANCE_HIGH
            )
        )
        val openApp = PendingIntent.getActivity(
            context, 2,
            Intent(context, MainActivity::class.java).apply { flags = Intent.FLAG_ACTIVITY_SINGLE_TOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        nm.notify(
            NOTIFICATION_ID,
            NotificationCompat.Builder(context, if (discreet) TrackingService.CHANNEL_ID else ALERT_CHANNEL_ID)
                .setContentTitle(context.getString(if (discreet) R.string.resume_notification_title_discreet else R.string.resume_notification_title))
                .setContentText(context.getString(if (discreet) R.string.resume_notification_text_discreet else R.string.resume_notification_text))
                .setSmallIcon(R.drawable.ic_notification)
                .setContentIntent(openApp)
                .setAutoCancel(true)
                .setSilent(discreet)
                .setPriority(if (discreet) NotificationCompat.PRIORITY_LOW else NotificationCompat.PRIORITY_HIGH)
                .build()
        )
    }

    /** El seguimiento ya está en marcha: el pedido de reanudar no va más. */
    fun clearRequest(context: Context) =
        context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
}
