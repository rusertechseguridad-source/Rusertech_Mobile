package com.rusertech.mobile.data.remote.interceptor

import android.util.Log
import com.rusertech.mobile.BuildConfig
import com.rusertech.mobile.data.local.prefs.UserPreferences
import com.rusertech.mobile.data.remote.api.AuthEventBus
import com.rusertech.mobile.data.remote.api.Routes
import com.rusertech.mobile.data.repository.DeviceRepository
import com.rusertech.mobile.di.ApplicationScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.Response
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Credencial y motivo de rechazo de cada pedido al servidor.
 *
 * - 1.3.0: si hay sesión, agrega `Authorization: Bearer <token de /auth>` y
 *   quita `X-Hub-Api-Key`.
 * - 403 → acceso revocado: se detiene el tracking. La credencial NO se borra
 *   acá: una suspensión temporal se recupera sola. En los viajes no detiene nada
 *   ([Routes.isTrip]): se consulta a /auth, que confirma si es una baja.
 * - 401 → token vencido o desconocido: el tracking sigue y se avisa, y se pide
 *   un token nuevo a /auth (como máximo una vez por minuto). La cola reintenta
 *   sola con el token nuevo.
 *
 * FIX-3: login, /activate y /auth quedan FUERA: ahí un 401/403 habla de lo que
 * el conductor acaba de cargar, no de la sesión de tracking.
 */
@Singleton
class AuthInterceptor @Inject constructor(
    private val authEventBus: AuthEventBus,
    private val userPreferences: UserPreferences,
    @ApplicationScope private val appScope: CoroutineScope,
    // Lazy: DeviceRepository usa el Retrofit que lleva este interceptor.
    private val deviceRepository: dagger.Lazy<DeviceRepository>
) : Interceptor {

    private companion object {
        const val TAG = "AuthInterceptor"
        const val REAUTH_MIN_INTERVAL_MS = 60_000L
    }

    private val backendHost = BuildConfig.BACKEND_BASE_URL.toHttpUrl().host
    private val reauthRunning = AtomicBoolean(false)
    private val lastReauthAt = AtomicLong(0)

    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        if (original.url.host != backendHost) return chain.proceed(original)

        val path = original.url.encodedPath
        val withoutCredential = Routes.matches(path, Routes.NO_CREDENTIAL)
        val builder = original.newBuilder().header("X-App-Version", BuildConfig.VERSION_NAME)

        var usedToken: String? = null
        if (!withoutCredential) {
            // Hilo de OkHttp: la primera lectura descifra el token guardado.
            userPreferences.bearerToken()?.let { token ->
                builder.header("Authorization", "Bearer $token").removeHeader("X-Hub-Api-Key")
                usedToken = token
            }
        }

        val response = chain.proceed(builder.build())
        if (withoutCredential) return response

        when (response.code) {
            // En los viajes, un 403 puede ser de ese viaje y no del teléfono: no
            // corta el seguimiento. Si es una baja, la confirma /auth.
            403 -> if (Routes.isTrip(path)) usedToken?.let { reauthenticate(it) } else authEventBus.notifyAccessRevoked()
            401 -> {
                authEventBus.notifyCredentialWarning()
                usedToken?.let { reauthenticate(it) }
            }
        }
        return response
    }

    /** Token nuevo de /auth tras un 401 (o un 403 de los viajes), como máximo una vez por minuto. */
    private fun reauthenticate(rejectedToken: String) {
        val now = System.currentTimeMillis()
        if (now - lastReauthAt.get() < REAUTH_MIN_INTERVAL_MS) return
        if (!reauthRunning.compareAndSet(false, true)) return
        lastReauthAt.set(now)
        appScope.launch {
            try {
                val outcome = deviceRepository.get().authenticate(rejectedToken)
                Log.w(TAG, "Token pedido de nuevo a /auth: $outcome")
            } catch (e: Exception) {
                Log.w(TAG, "No se pudo renovar el token: ${e.javaClass.simpleName}")
            } finally {
                reauthRunning.set(false)
            }
        }
    }
}
