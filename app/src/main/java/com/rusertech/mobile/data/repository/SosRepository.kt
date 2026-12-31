package com.rusertech.mobile.data.repository

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.google.android.gms.location.CurrentLocationRequest
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import com.rusertech.mobile.data.local.prefs.UserPreferences
import com.rusertech.mobile.di.ApplicationScope
import com.rusertech.mobile.domain.model.EventType
import com.rusertech.mobile.domain.model.LocationPoint
import com.rusertech.mobile.domain.model.UserIdentity
import com.rusertech.mobile.service.TrackingService
import com.rusertech.mobile.util.BatteryUtil
import com.rusertech.mobile.util.NetworkUtil
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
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
    private val locationRepository: LocationRepository,
    private val userRepository: UserRepository,
    private val prefs: UserPreferences,
    private val networkUtil: NetworkUtil,
    private val fusedClient: FusedLocationProviderClient,
    @ApplicationScope private val appScope: CoroutineScope
) {
    /** Resultado del disparo, para que la pantalla no confirme de más. */
    enum class Result {
        /** Sin conductor registrado: no hay a quién atribuir el SOS. */
        NO_IDENTITY,
        /** Guardado con posición actual y con red: el envío ya está en curso. */
        SAVED,
        /** Guardado con posición actual pero sin red: sale cuando vuelva la conexión. */
        SAVED_OFFLINE,
        /**
         * Guardado con la última posición conocida, de hace más de 2 minutos
         * (staleLocation). Sale con o sin red; el conductor tiene que saber
         * que no lo ubican donde está ahora.
         */
        SAVED_STALE,
        /**
         * Guardado SIN ninguna posición conocida: sale igual, sin ubicación, y
         * se pide un fix para mandarla apenas aparezca.
         */
        QUEUED_NO_POSITION,
        /** Ya salió, sin ubicación; se sigue buscando una para mandarla. */
        SENT_NO_POSITION,
        /** No se pudo guardar en el teléfono: hay que volver a intentarlo. */
        FAILED
    }

    private val repeatGuard = SosRepeatGuard<CompletableDeferred<Result>>(
        windowMs = SOS_REPEAT_WINDOW_MS,
        clock = { SystemClock.elapsedRealtime() }
    )

    // Un solo empuje de la cola y un solo pedido de fix a la vez, aunque el
    // conductor apriete muchas veces seguidas.
    private val reconfirmSyncRunning = AtomicBoolean(false)
    private val reconfirmSyncRerun = AtomicBoolean(false)
    private val oneShotFixRunning = AtomicBoolean(false)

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
            try {
                dispatch(silent, saved)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Una excepción no capturada en el scope de aplicación cierra la
                // app (y con ella el seguimiento). Se registra y la pantalla
                // recibe FAILED para que el conductor vuelva a intentar.
                Log.e("SosRepository", "El SOS no se pudo guardar", e)
            }
        }
        // Si el guardado no llegó a confirmarse, la pantalla no queda
        // esperando: se informa FAILED para que el conductor lo reintente.
        job.invokeOnCompletion {
            if (!saved.isCompleted) {
                // Un SOS que no se guardó no frena al siguiente intento. Se
                // libera antes de completar: quien espera este resultado y
                // vuelve a intentar encuentra el lugar libre.
                repeatGuard.release(saved)
                saved.complete(Result.FAILED)
            }
        }
        return saved.await()
    }

    private suspend fun dispatch(silent: Boolean, saved: CompletableDeferred<Result>) {
        val identity = userRepository.userIdentity.firstOrNull()
        if (identity == null) {
            saved.complete(Result.NO_IDENTITY)
            return
        }
        // A1: solo un fix reciente cuenta como posición actual. Sin él,
        // EventRepository usa el último punto guardado y marca el evento
        // con staleLocation y su antigüedad.
        val location = TrackingService.freshLocation()

        // A2: ver SosRepeatGuard. Si el SOS vigente no se pudo guardar, esta
        // pulsación lo intenta de nuevo.
        val key = "${identity.documentId}|${identity.plate}"
        while (true) {
            val previous = repeatGuard.claimOrReuse(key, location != null, saved) ?: break
            val result = previous.await()
            if (result != Result.FAILED) {
                confirmByTouch(silent)
                saved.complete(reconfirm(result, identity))
                return
            }
        }

        val online = networkUtil.isOnline()
        eventRepository.createEvent(
            EventType.SOS, identity, location?.latitude, location?.longitude,
            metadata = mapOf(
                "battery" to BatteryUtil.getLevel(context).toString(),
                "network" to if (online) "online" else "offline"
            ),
            // Viaje activo al momento del disparo (null en Seguimiento Libre).
            tripId = prefs.activeTrip.firstOrNull()?.tripId,
            onSaved = { position ->
                // La vibración confirma un SOS ya guardado en el teléfono.
                confirmByTouch(silent)
                // Con el seguimiento detenido nadie manda una posición después:
                // una vieja (por ejemplo, la del último viaje) no alcanza.
                if (position != EventRepository.SavedPosition.CURRENT) requestFixForQueuedSos(identity)
                saved.complete(
                    when (position) {
                        EventRepository.SavedPosition.NONE -> Result.QUEUED_NO_POSITION
                        EventRepository.SavedPosition.STALE -> Result.SAVED_STALE
                        EventRepository.SavedPosition.CURRENT ->
                            if (online) Result.SAVED else Result.SAVED_OFFLINE
                    }
                )
            }
        )
    }

    /**
     * Pulsación absorbida por la ventana de SOS repetido: no crea otro evento,
     * pero si ahora hay red empuja la cola, por si el SOS vigente quedó sin
     * enviar (sin señal o con un envío inmediato fallido). El servidor
     * descarta los duplicados, así que reenviar es seguro. El texto refleja la
     * red de ahora, no la del primer toque.
     */
    private suspend fun reconfirm(previous: Result, identity: UserIdentity): Result {
        val online = networkUtil.isOnline()
        if (online) pushQueue(identity)
        // P-17: el SOS sin ubicación pudo haber salido, o haber recibido ya su
        // posición (fix único o seguimiento). Se mira solo el SOS.
        val noPosition = previous == Result.QUEUED_NO_POSITION || previous == Result.SENT_NO_POSITION
        val state = if (noPosition) eventRepository.sosWithoutPosition() else null
        if (state != null) requestFixForQueuedSos(identity)
        return when {
            state == EventRepository.SosWithoutPosition.UNSENT -> Result.QUEUED_NO_POSITION
            state == EventRepository.SosWithoutPosition.SENT -> Result.SENT_NO_POSITION
            noPosition || previous == Result.SAVED || previous == Result.SAVED_OFFLINE ->
                if (online) Result.SAVED else Result.SAVED_OFFLINE
            else -> previous
        }
    }

    /**
     * Empuja la cola de eventos, una sincronización a la vez. Un pedido que
     * llega mientras otra corre no se pierde (P-20): queda marcado y la
     * sincronización vuelve a correr al terminar, así incluye lo guardado
     * después de que empezó.
     */
    private fun pushQueue(identity: UserIdentity) {
        reconfirmSyncRerun.set(true)
        if (!reconfirmSyncRunning.compareAndSet(false, true)) return
        appScope.launch {
            try {
                while (reconfirmSyncRerun.getAndSet(false)) {
                    eventRepository.syncPending(identity)
                }
            } finally {
                reconfirmSyncRunning.set(false)
            }
            // Un pedido que llegó entre la última vuelta y la liberación.
            if (reconfirmSyncRerun.get()) pushQueue(identity)
        }
    }

    /**
     * SOS guardado sin la posición actual con el seguimiento detenido: el SOS ya
     * sale (sin ubicación o con una vieja), pero nadie está pidiendo otra. Se pide un fix único
     * al sistema y, si llega, se manda como una posición más (y completa el
     * SOS si todavía no había salido). Con el seguimiento activo no hace
     * falta: el servicio manda cada posición.
     */
    @SuppressLint("MissingPermission") // se verifica el permiso antes de pedir el fix
    private fun requestFixForQueuedSos(identity: UserIdentity) {
        if (TrackingService.isRunning.value) return
        val granted = ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) return
        if (!oneShotFixRunning.compareAndSet(false, true)) return
        appScope.launch {
            try {
                val cancel = CancellationTokenSource()
                // Play Services corta el pedido a los 2 min aunque el CPU
                // duerma; el withTimeoutOrNull es un tope de respaldo. Un fix
                // en caché de más de 30 s no sirve: sería anterior al SOS.
                val request = CurrentLocationRequest.Builder()
                    .setPriority(Priority.PRIORITY_HIGH_ACCURACY)
                    .setDurationMillis(ONE_SHOT_FIX_TIMEOUT_MS)
                    .setMaxUpdateAgeMillis(ONE_SHOT_FIX_MAX_CACHE_MS)
                    .build()
                val fix = try {
                    withTimeoutOrNull(ONE_SHOT_FIX_TIMEOUT_MS + 5_000L) {
                        fusedClient.getCurrentLocation(request, cancel.token).await()
                    }
                } finally {
                    cancel.cancel()
                    // Libre apenas termina el pedido: el envío que sigue puede
                    // tardar con mala señal y no tiene que frenar otro pedido.
                    oneShotFixRunning.set(false)
                }
                if (fix != null) {
                    eventRepository.onFixAvailable(identity, fix.latitude, fix.longitude)
                    // El SOS pudo haber salido ya sin ubicación: esta posición
                    // le dice al operador dónde está el conductor.
                    val nowMs = System.currentTimeMillis()
                    val ageMs = TrackingService.fixAgeMs(fix)
                    locationRepository.saveLocation(identity, LocationPoint(
                        latitude = fix.latitude, longitude = fix.longitude,
                        accuracy = fix.accuracy, speed = if (fix.hasSpeed()) fix.speed else LocationPoint.SPEED_UNKNOWN,
                        heading = if (fix.hasBearing()) fix.bearing else 0f,
                        altitude = fix.altitude,
                        battery = BatteryUtil.getLevel(context),
                        timestamp = TrackingService.fixTimestamp(fix, nowMs),
                        tripId = prefs.activeTrip.firstOrNull()?.tripId,
                        fixAgeSeconds = ageMs?.div(1000)
                    ), recordTimeMs = TrackingService.recordTime(fix, ageMs, nowMs), now = true)
                } else {
                    Log.w("SosRepository", "Sin fix para el SOS en cola; se reintenta al volver a la pantalla o al activar la ubicación")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                oneShotFixRunning.set(false)
                Log.w("SosRepository", "No se pudo pedir un fix para el SOS en cola", e)
            }
        }
    }

    /**
     * Reintento del fix único para un SOS sin ubicación, haya salido o no, con
     * el seguimiento detenido. Lo llama la pantalla principal al volver a
     * primer plano y cuando el conductor activa la ubicación del teléfono:
     * siempre con la app en pantalla. Sin un SOS así no hace nada.
     */
    suspend fun retryQueuedSos() {
        if (TrackingService.isRunning.value) return
        if (!eventRepository.hasAwaitingFix() && eventRepository.sosWithoutPosition() == null) return
        val identity = userRepository.userIdentity.firstOrNull() ?: return
        requestFixForQueuedSos(identity)
    }

    private companion object {
        // A2: ventana de SOS repetido por conductor (ver SosRepeatGuard).
        const val SOS_REPEAT_WINDOW_MS = 30_000L
        // Tiempo máximo de espera del fix único para un SOS en cola.
        const val ONE_SHOT_FIX_TIMEOUT_MS = 120_000L
        // Antigüedad máxima de un fix en caché aceptado por ese pedido.
        const val ONE_SHOT_FIX_MAX_CACHE_MS = 30_000L
    }

    /**
     * Confirmación por vibración. Normal: 300 ms. Silencioso (custodia): un
     * "clic" corto, como el de una tecla, que el custodio siente en la mano y
     * que no se oye ni se ve (docs/PERFILES.md).
     */
    private fun confirmByTouch(silent: Boolean) {
        val effect = if (!silent) {
            VibrationEffect.createOneShot(300, VibrationEffect.DEFAULT_AMPLITUDE)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)
        } else {
            VibrationEffect.createOneShot(50, VibrationEffect.DEFAULT_AMPLITUDE)
        }
        vibrate(effect)
    }

    private fun vibrate(effect: VibrationEffect) {
        try {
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
