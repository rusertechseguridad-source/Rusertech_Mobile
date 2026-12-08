package com.rusertech.mobile.data.remote.interceptor

import android.util.Log
import com.rusertech.mobile.BuildConfig
import com.rusertech.mobile.data.local.prefs.UserPreferences
import com.rusertech.mobile.data.remote.api.ActivationApi
import com.rusertech.mobile.data.remote.api.AuthEventBus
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
 * Credencial y motivo de rechazo de cada pedido a la Mobile API.
 *
 * - 1.2.0: si el teléfono está activado, agrega `Authorization: Bearer` (la
 *   credencial del teléfono) y quita `X-Hub-Api-Key`. Con las dos, la API
 *   usa el Bearer.
 * - 403 → acceso revocado (teléfono dado de baja, conductor o avl_user
 *   inactivo; la API no dice cuál): se detiene el tracking. La credencial NO
 *   se borra acá: una suspensión temporal se recupera sola al reactivar. Si
 *   el teléfono fue dado de baja, lo resuelve el canje del próximo código.
 * - 401 → credencial desconocida: el tracking sigue y se avisa. Con Bearer,
 *   si todavía está el `requestID` de la activación, se intenta recuperar la
 *   credencial vigente (una consulta tardía pudo haberla reemplazado).
 *
 * FIX-3: login y activación quedan FUERA: ahí un 401/403 habla de lo que el
 * conductor acaba de tipear, no de la credencial de tracking.
 */
@Singleton
class AuthInterceptor @Inject constructor(
    private val authEventBus: AuthEventBus,
    private val userPreferences: UserPreferences,
    @ApplicationScope private val appScope: CoroutineScope,
    // Lazy: ActivationApi sale del Retrofit que usa este interceptor.
    private val activationApi: dagger.Lazy<ActivationApi>
) : Interceptor {

    private companion object {
        const val TAG = "AuthInterceptor"
        const val LOGIN_PATH = "/mobile/login"
        const val ACTIVATE_PATH = "/mobile/activate"
        const val RECOVERY_MIN_INTERVAL_MS = 60_000L
    }

    private val backendHost = BuildConfig.BACKEND_BASE_URL.toHttpUrl().host
    private val requestIdForgotten = AtomicBoolean(false)
    private val recoveryRunning = AtomicBoolean(false)
    private val lastRecoveryAt = AtomicLong(0)

    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        if (original.url.host != backendHost) return chain.proceed(original)

        val path = original.url.encodedPath
        val withoutCredential = path.contains(LOGIN_PATH) || path.contains(ACTIVATE_PATH)
        val builder = original.newBuilder().header("X-App-Version", BuildConfig.VERSION_NAME)

        var usedBearer = false
        if (!withoutCredential) {
            // Hilo de OkHttp: la primera lectura descifra la credencial guardada.
            userPreferences.bearerToken()?.let { token ->
                builder.header("Authorization", "Bearer $token").removeHeader("X-Hub-Api-Key")
                usedBearer = true
            }
        }

        val response = chain.proceed(builder.build())
        if (withoutCredential) return response

        when (response.code) {
            403 -> authEventBus.notifyAccessRevoked()
            401 -> {
                authEventBus.notifyCredentialWarning()
                if (usedBearer) recoverCredential()
            }
            else -> if (usedBearer && response.isSuccessful && requestIdForgotten.compareAndSet(false, true)) {
                // Primera llamada con Bearer aceptada: la API ya no entrega
                // credenciales para esa solicitud y el requestID sobra (P-59).
                appScope.launch { userPreferences.setActivationRequestId(null) }
            }
        }
        return response
    }

    /** Pide la credencial vigente con el requestID guardado, como máximo una vez por minuto. */
    private fun recoverCredential() {
        val now = System.currentTimeMillis()
        if (now - lastRecoveryAt.get() < RECOVERY_MIN_INTERVAL_MS) return
        if (!recoveryRunning.compareAndSet(false, true)) return
        lastRecoveryAt.set(now)
        appScope.launch {
            try {
                val requestId = userPreferences.activationRequestId() ?: return@launch
                val res = activationApi.get().activationStatus(userPreferences.installationId(), requestId)
                val body = res.body()
                val token = body?.deviceToken
                if (res.isSuccessful && body?.status == "approved" && !token.isNullOrBlank()) {
                    userPreferences.saveDeviceActivation(
                        token = token,
                        documentId = body.driver?.documentID ?: "",
                        driverName = body.driver?.name ?: ""
                    )
                    Log.w(TAG, "Credencial del teléfono recuperada tras un 401")
                }
            } catch (e: Exception) {
                Log.w(TAG, "No se pudo recuperar la credencial: ${e.javaClass.simpleName}")
            } finally {
                recoveryRunning.set(false)
            }
        }
    }
}
