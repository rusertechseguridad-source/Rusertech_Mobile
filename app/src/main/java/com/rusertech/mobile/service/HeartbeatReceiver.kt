package com.rusertech.mobile.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.rusertech.mobile.data.local.prefs.UserPreferences
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Alarma del registro cada 30 s. Es un receiver y no una llamada directa al
 * servicio porque, desde Android 8, con el proceso muerto el sistema rechaza
 * esa llamada; un receiver se entrega igual y puede retomar el seguimiento.
 */
@AndroidEntryPoint
class HeartbeatReceiver : BroadcastReceiver() {
    @Inject lateinit var userPreferences: UserPreferences

    override fun onReceive(context: Context, intent: Intent) {
        if (TrackingService.deliverHeartbeatAlarm()) return
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                TrackingResume.resume(context.applicationContext, userPreferences)
            } catch (e: Exception) {
                android.util.Log.e("HeartbeatReceiver", "Fallo al reanudar", e)
            } finally {
                pendingResult.finish()
            }
        }
    }
}
