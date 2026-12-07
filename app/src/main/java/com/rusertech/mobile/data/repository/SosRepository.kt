package com.rusertech.mobile.data.repository

import android.content.Context
import android.os.Build
import android.os.SystemClock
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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Disparo del pedido de ayuda (MOB_SOS). Único punto de entrada para todas las
 * pantallas que muestran el botón de pánico, así el evento sale siempre con la
 * misma forma: posición del último fix si es reciente (si no, la política de
 * posición de [EventRepository]), viaje activo, batería y estado de red.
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
    /** Resultado del disparo, para que la pantalla no confirme de más. */
    enum class Result {
        /** Sin conductor registrado: no hay a quién atribuir el SOS. */
        NO_IDENTITY,
        /** Guardado con posición y con red: el envío ya está en curso. */
        SAVED,
        /** Guardado con posición pero sin red: sale cuando vuelva la conexión. */
        SAVED_OFFLINE,
        /** Guardado SIN ninguna posición conocida: queda en cola hasta el primer fix. */
        QUEUED_NO_POSITION,
        /** No se pudo guardar en el teléfono: hay que volver a intentarlo. */
        FAILED
    }

    /**
     * Guarda el SOS y lo despacha. Corre en el scope de aplicación: si la
     * pantalla que lo disparó se destruye en ese instante, el SOS se completa
     * igual.
     *
     * Devuelve apenas el SOS queda guardado en el teléfono, sin esperar al
     * servidor: la confirmación (vibración y texto) no depende de la señal.
     * El envío sigue en segundo plano y, si falla, lo reintenta la
     * sincronización.
     */
    suspend fun fire(silent: Boolean): Result {
        val saved = CompletableDeferred<Result>()
        val job = appScope.launch {
            val identity = userRepository.userIdentity.firstOrNull()
            if (identity == null) {
                saved.complete(Result.NO_IDENTITY)
                return@launch
            }
            // A2: si este conductor ya disparó un SOS hace menos de
            // SOS_REPEAT_WINDOW_MS, la nueva pulsación no crea otro evento (ni
            // otro aviso al operador): confirma con el resultado del anterior.
            // Si ese SOS anterior no se pudo guardar, esta pulsación lo
            // intenta de nuevo.
            val key = "${identity.documentId}|${identity.plate}"
            while (true) {
                val previous = claimOrReuse(key, saved) ?: break
                val result = previous.await()
                if (result != Result.FAILED) {
                    if (!silent) vibrate()
                    saved.complete(result)
                    return@launch
                }
            }
            // A1: solo un fix reciente cuenta como posición actual. Sin él,
            // EventRepository usa el último punto guardado y marca el evento
            // con staleLocation y su antigüedad.
            val location = TrackingService.freshLocation()
            val online = networkUtil.isOnline()
            eventRepository.createEvent(
                EventType.SOS, identity, location?.latitude, location?.longitude,
                metadata = mapOf(
                    "battery" to BatteryUtil.getLevel(context).toString(),
                    "network" to if (online) "online" else "offline"
                ),
                // Viaje activo al momento del disparo (null en Seguimiento Libre).
                tripId = prefs.activeTrip.firstOrNull()?.tripId,
                onSaved = { awaitingFix ->
                    // La vibración confirma un SOS ya guardado en el teléfono.
                    if (!silent) vibrate()
                    saved.complete(
                        when {
                            awaitingFix -> Result.QUEUED_NO_POSITION
                            online -> Result.SAVED
                            else -> Result.SAVED_OFFLINE
                        }
                    )
                }
            )
        }
        // Si el guardado falla antes de confirmar, la pantalla no queda
        // esperando: se informa FAILED para que el conductor lo reintente.
        job.invokeOnCompletion { cause ->
            if (!saved.isCompleted) {
                Log.e("SosRepository", "El SOS no se pudo guardar", cause)
                // Un SOS que no se guardó no frena al siguiente intento. Se
                // libera antes de completar: quien espera este resultado y
                // vuelve a intentar encuentra el lugar libre.
                synchronized(this) { if (recent?.result === saved) recent = null }
                saved.complete(Result.FAILED)
            }
        }
        return saved.await()
    }

    /** Último SOS disparado: conductor, instante (reloj monotónico) y resultado. */
    private class RecentSos(val key: String, val atMs: Long, val result: CompletableDeferred<Result>)

    private var recent: RecentSos? = null  // protegido por synchronized(this)

    /**
     * Devuelve el resultado del SOS anterior si es del mismo conductor y de
     * hace menos de [SOS_REPEAT_WINDOW_MS]. Si no, registra [saved] como el
     * SOS vigente y devuelve null: hay que crear el evento.
     */
    private fun claimOrReuse(key: String, saved: CompletableDeferred<Result>): CompletableDeferred<Result>? =
        synchronized(this) {
            val now = SystemClock.elapsedRealtime()
            val last = recent
            if (last != null && last.key == key && now - last.atMs < SOS_REPEAT_WINDOW_MS) {
                last.result
            } else {
                recent = RecentSos(key, now, saved)
                null
            }
        }

    private companion object {
        // A2: un conductor en pánico aprieta varias veces; cada SOS genera un
        // aviso al operador. La ventana cuenta desde la pulsación que creó el
        // SOS vigente y no se estira con las siguientes: pasado ese tiempo,
        // una pulsación nueva es un SOS nuevo.
        const val SOS_REPEAT_WINDOW_MS = 30_000L
    }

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
