package com.rusertech.mobile.service

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import com.rusertech.mobile.data.local.prefs.UserPreferences
import com.rusertech.mobile.data.repository.LocationRepository
import com.rusertech.mobile.util.OemUtil
import com.rusertech.mobile.util.RebootCut
import com.rusertech.mobile.util.RebootCutPolicy
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/**
 * Anota en qué arranque del teléfono se registró y de cuál avisó el sistema.
 * Con eso reconoce un seguimiento cortado por un reinicio ([RebootCutPolicy]).
 * Es solo para avisarle al conductor: una falla acá nunca frena el seguimiento.
 */
class RebootWatch @Inject constructor(
    @ApplicationContext private val context: Context,
    private val prefs: UserPreferences,
    private val locationRepository: LocationRepository
) {
    /**
     * El sistema avisó que el teléfono arrancó: la app puede retomar sola. Con
     * tope de tiempo: Android da una ventana corta para arrancar el servicio.
     */
    suspend fun onBootNotified() = guarded {
        withTimeoutOrNull(BOOT_WRITE_MAX_MS) {
            bootCount()?.let { prefs.setNotifiedBoot(it) }
            // El conductor abrió la app antes de este aviso y se anotó un
            // bloqueo que no era tal. Con el permiso apagado sí lo es: el
            // aviso llegó solo porque la app ya estaba abierta.
            val bootedAt = System.currentTimeMillis() - SystemClock.elapsedRealtime()
            val cut = prefs.rebootCut.first()
            if (cut != null && cut.blocked && cut.to >= bootedAt && OemUtil.autostartAllowed(context) != false) {
                // El hueco largo se avisa igual, con su causa real.
                val gap = cut.from?.let { cut.to - it } ?: 0
                prefs.setRebootCut(if (gap >= RebootCutPolicy.LOCKED_MIN_GAP_MS) cut.copy(blocked = false) else null)
            }
        }
    }

    /**
     * Empieza a registrar. Se llama antes de guardar que hay un seguimiento en
     * curso y antes del primer punto: necesita los valores anteriores.
     */
    suspend fun onTrackingStarting() = guarded {
        val boot = bootCount() ?: return@guarded
        val marks = prefs.bootMarks()
        if (marks.trackedBoot == boot) return@guarded
        val now = System.currentTimeMillis()
        val from = lastRecordBefore(now)
        val cause = RebootCutPolicy.cause(
            wasTracking = prefs.isTrackingSnapshot(),
            trackedBoot = marks.trackedBoot, notifiedBoot = marks.notifiedBoot, currentBoot = boot,
            autostart = OemUtil.autostartAllowed(context), uptimeMs = SystemClock.elapsedRealtime(),
            gapMs = from?.let { now - it }
        )
        if (cause != RebootCutPolicy.Cause.NONE) {
            prefs.setRebootCut(RebootCut(from, now, blocked = cause == RebootCutPolicy.Cause.BLOCKED))
            Log.w(TAG, "El teléfono se reinició con el seguimiento en curso: $cause")
        }
        prefs.setTrackedBoot(boot)
    }

    /** Último registro guardado. Si no se puede leer, el corte se avisa igual, sin la hora de inicio. */
    private suspend fun lastRecordBefore(now: Long): Long? = try {
        locationRepository.lastKnownPoint()?.timestamp?.takeIf { it < now }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "No se pudo leer el último registro", e)
        null
    }

    private fun bootCount(): Int? =
        Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1).takeIf { it >= 0 }

    private suspend fun guarded(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "No se pudo revisar el reinicio", e)
        }
    }

    private companion object {
        const val TAG = "RebootWatch"
        const val BOOT_WRITE_MAX_MS = 2_000L
    }
}
