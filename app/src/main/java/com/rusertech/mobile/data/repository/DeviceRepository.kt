package com.rusertech.mobile.data.repository

import android.util.Log
import com.rusertech.mobile.data.local.db.AttachmentDao
import com.rusertech.mobile.data.local.db.EventDao
import com.rusertech.mobile.data.local.db.LocationDao
import com.rusertech.mobile.data.local.prefs.ActiveTrip
import com.rusertech.mobile.data.local.prefs.LocalAuthorization
import com.rusertech.mobile.data.local.prefs.UserPreferences
import com.rusertech.mobile.data.remote.api.ActivationApi
import com.rusertech.mobile.data.remote.api.ActivationRequest
import com.rusertech.mobile.data.remote.api.ApiErrorBody
import com.rusertech.mobile.data.remote.api.CloseAuthorizationRequest
import com.rusertech.mobile.data.remote.api.TripAuthorization
import com.rusertech.mobile.data.remote.api.TripAuthorizationApi
import com.rusertech.mobile.data.remote.api.TripAuthorizationRequest
import com.rusertech.mobile.domain.model.DriverState
import com.rusertech.mobile.util.NetworkUtil
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.IOException
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 1.2.0: activación del teléfono (métodos 12 y 13) y autorización por viaje
 * (métodos 14 a 16). Contrato en docs/METODOS_APP.md.
 *
 * Reglas:
 *  - R1: cada fila de Room guarda la patente y la autorización con que se
 *    registró; cerrar o cambiar la autorización no reescribe la cola.
 *  - R3: la cola sube siempre con la credencial del teléfono, haya o no
 *    autorización abierta.
 *  - El cierre es offline-tolerante: lo local se limpia ya y el cierre queda
 *    pendiente hasta que la API lo confirme (200, 404 o 409).
 */
@Singleton
class DeviceRepository @Inject constructor(
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context,
    private val prefs: UserPreferences,
    private val activationApi: ActivationApi,
    private val tripAuthApi: TripAuthorizationApi,
    private val locationDao: LocationDao,
    private val eventDao: EventDao,
    private val attachmentDao: AttachmentDao,
    private val networkUtil: NetworkUtil,
    private val json: Json,
    private val locationRepository: LocationRepository,
    private val eventRepository: EventRepository,
    private val attachmentRepository: AttachmentRepository
) {
    private companion object {
        const val TAG = "DeviceRepository"
        const val MSG_OFFLINE = "Sin conexión, probá de nuevo"
        const val MSG_RATE = "Demasiados intentos, esperá unos minutos"
    }

    // ------------------------------------------------------------------
    // Activación
    // ------------------------------------------------------------------

    suspend fun hasPendingActivation(): Boolean = prefs.activationRequestId() != null

    suspend fun hasPendingAuthClose(): Boolean = prefs.pendingAuthCloseSnapshot() != null

    /** Método 12. Éxito = solicitud guardada; la pantalla pasa a la espera. */
    suspend fun requestActivation(documentId: String, name: String, cuit: String): Result<Unit> = try {
        val res = activationApi.activate(
            ActivationRequest(
                fcmUser = prefs.installationId(),
                documentID = documentId.trim(),
                name = name.trim(),
                tenantID = cuit
            )
        )
        val body = res.body()
        when {
            res.isSuccessful && body != null && body.requestID.isNotBlank() -> {
                prefs.setActivationRequestId(body.requestID)
                Result.success(Unit)
            }
            res.code() == 429 -> { res.errorBody()?.close(); Result.failure(Exception(MSG_RATE)) }
            res.code() == 422 -> Result.failure(Exception(errorMessage(res.errorBody()?.string()) ?: "Datos inválidos"))
            else -> { res.errorBody()?.close(); Result.failure(Exception(MSG_OFFLINE)) }
        }
    } catch (e: IOException) {
        Result.failure(Exception(MSG_OFFLINE))
    } catch (e: Exception) {
        Log.w(TAG, "Pedido de activación falló: ${e.javaClass.simpleName}")
        Result.failure(Exception(MSG_OFFLINE))
    }

    sealed interface ActivationCheck {
        data class Pending(val checkAfterSeconds: Long?) : ActivationCheck
        data object Approved : ActivationCheck
        /** La solicitud ya no sirve: vuelve al formulario con [message]. */
        data class NeedsNewRequest(val message: String) : ActivationCheck
        data class Offline(val retryAfterSeconds: Long? = null) : ActivationCheck
    }

    /** Método 13. Una consulta; la pantalla de espera la repite cada 10 s. */
    suspend fun checkActivation(): ActivationCheck {
        val requestId = prefs.activationRequestId()
            ?: return ActivationCheck.NeedsNewRequest("")
        return try {
            val res = activationApi.activationStatus(prefs.installationId(), requestId)
            if (res.code() == 404) {
                res.errorBody()?.close()
                prefs.setActivationRequestId(null)
                return ActivationCheck.NeedsNewRequest("La solicitud no se encontró. Enviala de nuevo.")
            }
            if (res.code() == 429) {
                val retry = res.headers()["Retry-After"]?.toLongOrNull()
                res.errorBody()?.close()
                return ActivationCheck.Offline(retry)
            }
            val body = res.body()
            if (!res.isSuccessful || body == null) {
                res.errorBody()?.close()
                return ActivationCheck.Offline()
            }
            when (body.status) {
                "pending" -> ActivationCheck.Pending(body.checkAfterSeconds?.toLong())
                "approved" -> {
                    val token = body.deviceToken
                    if (token.isNullOrBlank()) {
                        prefs.setActivationRequestId(null)
                        ActivationCheck.NeedsNewRequest("La activación ya no es válida. Pedí una nueva.")
                    } else {
                        onApproved(token, body.driver?.documentID ?: "", body.driver?.name ?: "")
                        prefs.saveOperationalConfig(body.config)
                        ActivationCheck.Approved
                    }
                }
                "rejected" -> {
                    prefs.setActivationRequestId(null)
                    val reason = body.reason?.takeIf { it.isNotBlank() }
                    ActivationCheck.NeedsNewRequest(
                        (if (reason != null) "Solicitud rechazada: ${reason.trimEnd('.')}." else "Solicitud rechazada.") +
                            " Revisá tus datos y enviá una nueva solicitud."
                    )
                }
                "expired" -> {
                    prefs.setActivationRequestId(null)
                    ActivationCheck.NeedsNewRequest("La solicitud venció. Enviala de nuevo.")
                }
                else -> ActivationCheck.Offline()
            }
        } catch (e: Exception) {
            ActivationCheck.Offline()
        }
    }

    /**
     * Credencial aprobada. El requestID se conserva hasta la primera llamada
     * con Bearer que no dé 401 (P-59, lo borra AuthInterceptor). Las filas de
     * 1.1.x quedan con la patente de su login y la key compartida se borra.
     */
    private suspend fun onApproved(token: String, documentId: String, driverName: String) =
        withContext(NonCancellable) {
            val legacy = prefs.snapshot()?.takeIf { !it.deviceActivated }
            if (legacy != null) {
                // Lo pendiente de 1.1.x sale primero con su propia key (puede ser
                // de otro tenant que el de la activación). Lo que no salga queda
                // con su patente y su DNI y sube después con el Bearer.
                if (legacy.canSync && networkUtil.isOnline()) {
                    kotlinx.coroutines.withTimeoutOrNull(15_000L) {
                        runCatching { eventRepository.syncPending(legacy) }
                        runCatching { locationRepository.syncPending(legacy) }
                        runCatching { attachmentRepository.syncPending(legacy) }
                    }
                }
                if (legacy.plate.isNotBlank()) {
                    locationDao.backfillLegacy(legacy.plate, legacy.documentId)
                    eventDao.backfillLegacy(legacy.plate, legacy.documentId)
                    attachmentDao.backfillLegacy(legacy.plate, legacy.documentId)
                }
            }
            prefs.saveDeviceActivation(token, documentId, driverName)
            prefs.clearLegacyIdentity()
            // Lo que quedó en cola sale ya con la credencial del teléfono (R3).
            com.rusertech.mobile.data.remote.sync.SyncScheduler.enqueueSyncNow(context)
        }

    // ------------------------------------------------------------------
    // Código de viaje
    // ------------------------------------------------------------------

    sealed interface RedeemResult {
        data class Started(val needsTripCreation: Boolean) : RedeemResult
        data class Failed(val message: String) : RedeemResult
        /** 403: el teléfono fue dado de baja; vuelve a la activación. */
        data object Revoked : RedeemResult
    }

    /** Método 14. Antes manda el cierre pendiente: sin confirmarlo no se canjea. */
    suspend fun redeemTripCode(rawCode: String): RedeemResult {
        val code = rawCode.uppercase().filter { it.isLetterOrDigit() }
        if (code.length != 8) return RedeemResult.Failed("El código tiene 8 caracteres")
        if (!networkUtil.isOnline()) return RedeemResult.Failed(MSG_OFFLINE)
        if (!retryPendingAuthClose()) {
            return when (lastCloseCode) {
                403 -> { prefs.clearDevice(); RedeemResult.Revoked }
                401 -> RedeemResult.Failed("El servidor no reconoce este teléfono. Avisá al operador.")
                0 -> RedeemResult.Failed(MSG_OFFLINE)
                else -> RedeemResult.Failed("No se pudo cerrar el viaje anterior. Reintentá en un momento.")
            }
        }

        return try {
            val res = tripAuthApi.redeem(TripAuthorizationRequest(code))
            val body = res.body()
            when {
                res.isSuccessful && body != null -> RedeemResult.Started(adopt(body))
                res.code() == 409 -> {
                    val err = parseError(res.errorBody()?.string())
                    val open = err?.authorization
                    if (err?.reason == "open_authorization" && open != null) {
                        RedeemResult.Started(adopt(open))
                    } else {
                        RedeemResult.Failed(err?.message ?: "Ese código ya se usó")
                    }
                }
                res.code() == 404 -> { res.errorBody()?.close(); RedeemResult.Failed("Código inválido o vencido") }
                res.code() == 423 -> RedeemResult.Failed(
                    errorMessage(res.errorBody()?.string()) ?: "El operador bloqueó este vehículo"
                )
                res.code() == 429 -> { res.errorBody()?.close(); RedeemResult.Failed(MSG_RATE) }
                res.code() == 403 -> {
                    // Teléfono dado de baja o conductor inactivo: se vuelve a la
                    // activación. La cola y el cierre pendiente se conservan.
                    res.errorBody()?.close()
                    prefs.clearDevice()
                    RedeemResult.Revoked
                }
                res.code() == 401 -> {
                    res.errorBody()?.close()
                    RedeemResult.Failed("El servidor no reconoce este teléfono. Avisá al operador.")
                }
                else -> { res.errorBody()?.close(); RedeemResult.Failed("Error del servidor, intentá de nuevo") }
            }
        } catch (e: IOException) {
            RedeemResult.Failed(MSG_OFFLINE)
        } catch (e: Exception) {
            Log.w(TAG, "Canje falló: ${e.javaClass.simpleName}")
            RedeemResult.Failed("Error inesperado, intentá de nuevo")
        }
    }

    /**
     * Guarda la autorización y deja listo el modo. Devuelve true si es un
     * viaje que todavía no tiene viaje en la base (falta crearlo, método 4).
     */
    private suspend fun adopt(auth: TripAuthorization): Boolean {
        prefs.setAuthorization(
            LocalAuthorization(
                id = auth.authorizationID,
                plate = auth.plate,
                operationType = auth.operationType,
                profile = auth.profile,
                tripId = auth.tripID
            )
        )
        auth.config?.let { prefs.saveOperationalConfig(it) }
        val isTrip = auth.operationType != "free"
        val tripId = auth.tripID
        if (isTrip && tripId != null) {
            if (prefs.activeTrip.first()?.tripId != tripId) {
                prefs.setActiveTrip(ActiveTrip(tripId, "", "", "", System.currentTimeMillis()))
                prefs.setDriverState(DriverState.EN_ROUTE.value)
            }
        } else {
            // Libre (sin ActiveTrip: la pantalla lo muestra como seguimiento
            // libre) o viaje todavía sin crear.
            prefs.clearActiveTrip()
            prefs.setDriverState(null)
        }
        return isTrip && tripId == null
    }

    // ------------------------------------------------------------------
    // Cierre
    // ------------------------------------------------------------------

    /**
     * "Finalizar viaje" o "Terminar seguimiento". Lo local se limpia ya; el
     * cierre queda pendiente hasta que la API lo confirme.
     */
    suspend fun closeAuthorization() = withContext(NonCancellable) {
        if (!prefs.closeAuthorizationLocally(System.currentTimeMillis())) return@withContext
        retryPendingAuthClose()
    }

    /** Código HTTP del último intento de cierre (0 = sin respuesta). */
    @Volatile private var lastCloseCode = 0

    /** true si no queda cierre pendiente. Lo llaman SyncWorker, Splash y el canje. */
    suspend fun retryPendingAuthClose(): Boolean {
        val (id, closedAt) = prefs.pendingAuthCloseSnapshot() ?: return true
        return try {
            val res = tripAuthApi.close(id, CloseAuthorizationRequest(Instant.ofEpochMilli(closedAt).toString()))
            res.errorBody()?.close()
            lastCloseCode = res.code()
            when {
                // 200 = cerrada; 409 = ya estaba cerrada; 404 = no existe o es de otro teléfono.
                res.isSuccessful || res.code() == 409 || res.code() == 404 -> {
                    prefs.setPendingAuthClose(null)
                    true
                }
                // Regla 3: un 422 no se reintenta.
                res.code() == 422 -> {
                    Log.e(TAG, "Cierre de autorización rechazado por 422: se descarta")
                    prefs.setPendingAuthClose(null)
                    true
                }
                else -> false
            }
        } catch (e: Exception) {
            lastCloseCode = 0
            false
        }
    }

    /**
     * Método 16, al abrir la app con red. La autorización del servidor manda,
     * salvo la que el teléfono tiene pendiente de cierre (R1). Con error o sin
     * red no se toca nada.
     */
    suspend fun reconcileOnStart() {
        if (!networkUtil.isOnline() || !prefs.isDeviceActivated()) return
        val noPendingClose = retryPendingAuthClose()
        try {
            val res = tripAuthApi.active()
            if (!res.isSuccessful) { res.errorBody()?.close(); return }
            val text = res.body()?.use { it.string() }?.trim() ?: return
            val server = if (text.isEmpty() || text == "null") null
                else json.decodeFromString(TripAuthorization.serializer(), text)
            val local = prefs.authorizationSnapshot()
            when {
                server == null && local != null -> {
                    // El operador la cerró: se termina acá también. La cola sigue subiendo.
                    prefs.setAuthorization(null)
                    prefs.clearActiveTrip()
                    prefs.setDriverState(null)
                }
                server != null && server.authorizationID == prefs.pendingAuthCloseSnapshot()?.first -> {
                    // Sigue abierta en el servidor pero el conductor ya la terminó.
                    if (noPendingClose) Log.w(TAG, "Autorización cerrada localmente sigue abierta")
                }
                server != null && (local == null || local.id != server.authorizationID ||
                    local.tripId != server.tripID) -> adopt(server)
            }
        } catch (e: Exception) {
            Log.w(TAG, "No se pudo consultar la autorización abierta: ${e.javaClass.simpleName}")
        }
    }

    // ------------------------------------------------------------------

    private fun parseError(text: String?): ApiErrorBody? =
        text?.takeIf { it.isNotBlank() }?.let {
            runCatching { json.decodeFromString(ApiErrorBody.serializer(), it) }.getOrNull()
        }

    private fun errorMessage(text: String?): String? = parseError(text)?.message?.takeIf { it.isNotBlank() }
}
