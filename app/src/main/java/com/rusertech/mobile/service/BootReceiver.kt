package com.rusertech.mobile.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.rusertech.mobile.data.local.prefs.UserPreferences
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Al reiniciar el teléfono o actualizar la app, retoma el seguimiento en curso. */
@AndroidEntryPoint
class BootReceiver : BroadcastReceiver() {
    @Inject lateinit var userPreferences: UserPreferences
    @Inject lateinit var rebootWatch: RebootWatch

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED &&
            intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                if (intent.action == Intent.ACTION_BOOT_COMPLETED) rebootWatch.onBootNotified()
                TrackingResume.resume(context.applicationContext, userPreferences)
            } catch (e: Exception) {
                Log.e("BootReceiver", "Fallo al reanudar", e)
            } finally {
                pendingResult.finish()
            }
        }
    }
}
