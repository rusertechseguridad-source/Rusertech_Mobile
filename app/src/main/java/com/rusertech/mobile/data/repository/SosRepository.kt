package com.rusertech.mobile.data.repository

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import com.rusertech.mobile.data.local.prefs.UserPreferences
import com.rusertech.mobile.di.ApplicationScope
import com.rusertech.mobile.domain.model.EventType
import com.rusertech.mobile.service.TrackingService
import com.rusertech.mobile.util.BatteryUtil
import com.rusertech.mobile.util.NetworkUtil
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.firstOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Disparo del pedido de ayuda (MOB_SOS). Único punto de entrada para todas las
 * pantallas que muestran el botón de pánico, así el evento sale siempre con la
 * misma forma: posición del último fix (o la política de posición de
 * [EventRepository]), viaje activo, batería y estado de red.
 *
 * Modo silencioso: sin vibración. Lo usa el perfil de custodia, donde el
 * teléfono no puede delatar que se pidió ayuda.
 */
@Singleton
class SosRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val eventRepository: EventRepository,
    private val userRepository: UserRepository,
    private val prefs: UserPreferences,
    private val networkUtil: NetworkUtil,
    @ApplicationScope private val appScope: CoroutineScope
) {
    /**
     * Guarda el SOS y lo despacha. Corre en el scope de aplicación: si la
     * pantalla que lo disparó se destruye en ese instante, el SOS se completa
     * igual.
     *
     * @return false si no hay conductor registrado (no hay a quién atribuir el SOS).
     */
    suspend fun fire(silent: Boolean): Boolean = appScope.async {
        val identity = userRepository.userIdentity.firstOrNull() ?: return@async false
        val location = TrackingService.lastLocation.value
        eventRepository.createEvent(
            EventType.SOS, identity, location?.latitude, location?.longitude,
            metadata = mapOf(
                "battery" to BatteryUtil.getLevel(context).toString(),
                "network" to if (networkUtil.isOnline()) "online" else "offline"
            ),
            // Viaje activo al momento del disparo (null en Seguimiento Libre).
            tripId = prefs.activeTrip.firstOrNull()?.tripId
        )
        // La vibración confirma un SOS ya guardado en el teléfono.
        if (!silent) vibrate()
        true
    }.await()

    private fun vibrate() {
        try {
            val effect = VibrationEffect.createOneShot(300, VibrationEffect.DEFAULT_AMPLITUDE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager)
                    .defaultVibrator.vibrate(effect)
            } else {
                @Suppress("DEPRECATION")
                (context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator).vibrate(effect)
            }
        } catch (e: Exception) {
            // La vibración es solo confirmación: si falla, el SOS sale igual.
            Log.w("SosRepository", "Vibración de SOS falló", e)
        }
    }
}
