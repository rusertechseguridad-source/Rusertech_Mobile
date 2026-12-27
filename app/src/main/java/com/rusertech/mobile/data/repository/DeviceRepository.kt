package com.rusertech.mobile.data.repository

import android.util.Log
import com.rusertech.mobile.data.local.db.AttachmentDao
import com.rusertech.mobile.data.local.db.EventDao
import com.rusertech.mobile.data.local.db.LocationDao
import com.rusertech.mobile.data.local.prefs.ActiveTrip
import com.rusertech.mobile.data.local.prefs.LocalAuthorization
import com.rusertech.mobile.data.local.prefs.UserPreferences
import com.rusertech.mobile.data.remote.api.ActivateRequest
import com.rusertech.mobile.data.remote.api.ActivationApi
import com.rusertech.mobile.data.remote.api.AuthRequest
import com.rusertech.mobile.data.remote.api.HttpContract
import com.rusertech.mobile.data.remote.api.ServerSession
import com.rusertech.mobile.util.DriverPhoto
import kotlinx.coroutines.sync.withLock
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
 * 1.3.0: registro del teléfono en el servidor propio (/activate y /auth,
 * docs/CONTRATO_SERVIDOR.md) y autorización por viaje (métodos 14 a 16,
 * docs/METODOS_APP.md).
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
    private val authEventBus: com.rusertech.mobile.data.remote.api.AuthEventBus,
    private val locationRepository: LocationRepository,
    private val eventRepository: EventRepository,
    private val attachmentRepository: AttachmentRepository,
    private val ingestSender: IngestSender
) {
    private companion object {
        const val TAG = "DeviceRepository"
        const val MSG_OFFLINE = "Sin conexión, probá de nuevo"
        const val MSG_RATE = "Demasiados intentos, esperá unos minutos"
        const val MSG_ACTIVATE_FAILED = "No se pudo activar. Intentá de nuevo en un momento."
        const val MSG_NO_ASSET = "La activación quedó incompleta: así no se envía nada, tampoco un SOS. " +
            "Pedile un código nuevo al operador."
        const val AUTH_REUSE_MS = 60_000L
        /** Autorización local del modo de prueba (solo APK debug). */
        const val LOCAL_TEST_AUTH_PREFIX = "local-test-"
        /** Un SOS sin enviar de los últimos 30 min posterga el borrado del registro. */
        const val BUSY_SOS_WINDOW_MS = 30 * 60_000L
    }

    // ------------------------------------------------------------------
    // Registro del teléfono (1.3.0, servidor propio)
    // ------------------------------------------------------------------

    suspend fun hasPendingAuthClose(): Boolean = prefs.pendingAuthCloseSnapshot() != null

    /** Registrado con /activate pero todavía sin token de /auth. */
    suspend fun needsAuthRetry(): Boolean = prefs.hasActivationId() && !prefs.isDeviceActivated()

    /**
     * Mensaje si el teléfono está activado pero sin `assetID` (se perdió la
     * respuesta de /activate): sin él no sale ningún registro. null = está bien.
     */
    suspend fun missingAssetMessage(): String? =
        if (prefs.hasActivationId() && !prefs.hasAssetId()) MSG_NO_ASSET else null

    /** Registrado y con sesión; sin `assetID` hay que cargar otro código. */
    private suspend fun activated(): ActivateResult =
        missingAssetMessage()?.let { ActivateResult.Rejected(it) } ?: ActivateResult.Done

    /**
     * Las posiciones anteriores a esta activación pueden ser de otro conductor,
     * y lo que quedó sin enviar, de otro cliente: con un `assetID` distinto se
     * retiene antes de registrar nada nuevo.
     */
    private suspend fun saveNewActivation(code: String) = authLock.withLock {
        // Una sesión reciente es del código anterior: se pide otra.
        lastAuthOkAt = 0L
        prefs.setLastForeignPositionId(locationDao.lastId())
        val asset = prefs.assetId()?.toLongOrNull()
        // Está guardado pero no se pudo leer: seguir mezclaría las dos colas.
        if (asset == null && prefs.hasAssetId()) throw IOException("assetID ilegible por ahora")
        if (asset != null) ingestSender.claimQueue(asset)
        prefs.saveActivationId(code)
    }

    sealed interface ActivateResult {
        /** Registrado y con sesión: sigue el menú. */
        data object Done : ActivateResult
        data class Failed(val message: String) : ActivateResult
        /** El servidor rechazó el código (inválido o ya usado): hay que cargar otro. */
        data class Rejected(val message: String) : ActivateResult
        /** El servidor registró el teléfono pero todavía no dio el token. */
        data class Registered(val message: String) : ActivateResult
    }

    enum class AuthOutcome { OK, UNAUTHORIZED, OFFLINE, NO_CODE }

    private suspend fun isBusy(): Boolean =
        prefs.isTrackingSnapshot() || prefs.authorizationSnapshot() != null ||
            eventDao.countUnsentSosSince(System.currentTimeMillis() - BUSY_SOS_WINDOW_MS) > 0

    /** true una sola vez tras un rechazo de /auth, para avisarlo en la activación. */
    suspend fun consumeRevokedNotice(): Boolean {
        if (!prefs.activationRevokedNotice()) return false
        prefs.setActivationRevokedNotice(false)
        return true
    }

    /** "Cargar otro código": olvida el registro sin token y vuelve al formulario. */
    suspend fun forgetActivation() {
        if (!prefs.isDeviceActivated()) prefs.clearActivationId()
    }

    /**
     * `POST /activate` con el código y la selfie y, si el servidor lo acepta,
     * `POST /auth`. Un 409 puede ser este mismo teléfono (una respuesta
     * perdida): se prueba /auth antes de darlo por usado.
     */
    suspend fun activate(rawCode: String, selfieJpeg: ByteArray): ActivateResult =
        // El código es de un solo uso: salir de la pantalla no puede cortar el
        // pedido ni el guardado de la respuesta.
        withContext(NonCancellable) { register(rawCode, selfieJpeg) }

    private suspend fun register(rawCode: String, selfieJpeg: ByteArray): ActivateResult {
        val code = rawCode.trim().lowercase()
        if (!networkUtil.isOnline()) return ActivateResult.Failed(MSG_OFFLINE)
        var assetId: String? = null
        val status = try {
            val res = activationApi.activate(
                ActivateRequest(
                    activationID = code,
                    fcmUser = prefs.installationId(),
                    selfie = java.util.Base64.getEncoder().encodeToString(selfieJpeg)
                )
            )
            // 201: {"assetID": <número>}. Un cuerpo vacío o sin el campo no
            // frena la activación.
            if (res.isSuccessful) assetId = ServerSession.parseAssetId(json, res.body()?.use { it.string() })
            else res.errorBody()?.close()
            res.code()
        } catch (e: IOException) {
            return ActivateResult.Failed(MSG_OFFLINE)
        } catch (e: Exception) {
            Log.w(TAG, "Activación falló: ${e.javaClass.simpleName}")
            return ActivateResult.Failed(MSG_ACTIVATE_FAILED)
        }
        return when {
            status in 200..299 -> {
                // Si el Keystore falla acá, el próximo ACTIVAR recibe 409 y
                // recupera el registro por esa vía.
                // El assetID primero y aparte: si el código no se guarda, el
                // reintento recibe 409 y ese camino no trae el assetID.
                try {
                    prefs.saveAssetId(assetId)
                } catch (e: Exception) {
                    Log.e(TAG, "No se pudo guardar el assetID: ${e.javaClass.simpleName}")
                }
                try {
                    saveNewActivation(code)
                    // Es una clave: solo el APK de prueba (debug) la muestra en el
                    // log, para cotejarla con el servidor. La release nunca.
                    if (com.rusertech.mobile.BuildConfig.DEBUG) {
                        Log.d(TAG, "DEBUG /activate $status: fcmUser=${prefs.installationId()} assetID=$assetId")
                    }
                    if (assetId == null) Log.w(TAG, "/activate respondió $status sin assetID")
                } catch (e: Exception) {
                    Log.e(TAG, "No se pudo guardar el código: ${e.javaClass.simpleName}")
                    return ActivateResult.Failed("Teléfono registrado, pero no se pudo guardar el código. Tocá ACTIVAR de nuevo.")
                }
                DriverPhoto.save(context, selfieJpeg)
                prefs.setDriverPhotoAt(System.currentTimeMillis())
                when (authenticate()) {
                    AuthOutcome.OK -> activated()
                    AuthOutcome.OFFLINE -> ActivateResult.Registered(
                        "Teléfono registrado. Falta validar el ingreso: reintentá cuando haya señal."
                    )
                    AuthOutcome.UNAUTHORIZED -> ActivateResult.Rejected(
                        "El servidor no aceptó el ingreso con este código. Pedile uno nuevo al operador."
                    )
                    else -> ActivateResult.Registered(
                        "Teléfono registrado, pero el servidor todavía no habilitó el ingreso. Reintentá o avisá al operador."
                    )
                }
            }
            status == 409 -> {
                try {
                    saveNewActivation(code)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "No se pudo guardar el código: ${e.javaClass.simpleName}")
                    return ActivateResult.Failed("No se pudo guardar el código. Liberá espacio en el teléfono y tocá ACTIVAR de nuevo.")
                }
                when (authenticate()) {
                    AuthOutcome.OK -> {
                        // Este mismo teléfono ya lo había activado: la selfie
                        // de ahora queda como foto del conductor.
                        if (DriverPhoto.save(context, selfieJpeg)) prefs.setDriverPhotoAt(System.currentTimeMillis())
                        activated()
                    }
                    // Sin red no se sabe si es este teléfono: se conserva el
                    // código para reintentar, no se lo da por usado.
                    AuthOutcome.OFFLINE -> ActivateResult.Registered(
                        "No se pudo confirmar el código por falta de señal. Reintentá cuando haya conexión."
                    )
                    else -> {
                        prefs.clearActivationId()
                        ActivateResult.Rejected("Este código ya se usó. Pedile uno nuevo al operador.")
                    }
                }
            }
            status == 401 -> ActivateResult.Rejected("Código inválido o vencido. Pegalo de nuevo desde el mensaje o pedile uno nuevo al operador.")
            status == 413 -> ActivateResult.Failed("La foto es muy pesada. Sacala de nuevo.")
            status == 429 -> ActivateResult.Failed(MSG_RATE)
            else -> {
                Log.w(TAG, "/activate respondió $status")
                ActivateResult.Failed(MSG_ACTIVATE_FAILED)
            }
        }
    }

    private val authLock = kotlinx.coroutines.sync.Mutex()
    @Volatile private var lastAuthOkAt = 0L

    /**
     * `POST /auth`: token de sesión con la credencial del teléfono. Se llama
     * al activar, al abrir la app y cuando un pedido con Bearer da 401.
     * Un 401 acá no borra nada (401 ≠ 403): el seguimiento sigue guardando.
     */
    suspend fun authenticate(rejectedToken: String? = null): AuthOutcome = authLock.withLock {
        // Varios pedidos seguidos (apertura + un 401 en vuelo) usan el token
        // recién obtenido en lugar de pedir otro. Tras un 401, solo si ese
        // token ya no es el que el servidor rechazó [rejectedToken].
        if (System.currentTimeMillis() - lastAuthOkAt < AUTH_REUSE_MS && prefs.isDeviceActivated()) {
            if (rejectedToken == null) return@withLock AuthOutcome.OK
            val current = withContext(kotlinx.coroutines.Dispatchers.IO) { prefs.bearerToken() }
            if (current != null && current != rejectedToken) return@withLock AuthOutcome.OK
        }
        val code = prefs.activationId() ?: return@withLock AuthOutcome.NO_CODE
        try {
            val res = activationApi.auth(AuthRequest(ServerSession.credential(prefs.installationId(), code)))
            when {
                res.isSuccessful -> {
                    val session = ServerSession.parse(json, res.body()?.use { it.string() })
                    if (session == null) {
                        // Error del servidor, no un rechazo del código: no se
                        // borra nada y se reintenta como si faltara señal.
                        Log.e(TAG, "/auth respondió ${res.code()} sin token")
                        AuthOutcome.OFFLINE
                    } else if (!prefs.hasActivationId() || prefs.activationId().let { it != null && it != code }) {
                        // Se dio de baja o se cambió el código mientras viajaba
                        // el pedido: esta sesión ya no corresponde.
                        AuthOutcome.NO_CODE
                    } else {
                        onSession(session)
                        lastAuthOkAt = System.currentTimeMillis()
                        AuthOutcome.OK
                    }
                }
                res.code() == 401 || res.code() == 403 -> {
                    res.errorBody()?.close()
                    onActivationRejected()
                    AuthOutcome.UNAUTHORIZED
                }
                else -> { res.errorBody()?.close(); AuthOutcome.OFFLINE }
            }
        } catch (e: Exception) {
            if (e !is IOException) Log.w(TAG, "/auth falló: ${e.javaClass.simpleName}")
            AuthOutcome.OFFLINE
        }
    }

    /**
     * El servidor rechazó la credencial de /auth (código cambiado o dado de
     * baja): se borran el código y el assetID. Con una sesión abierta se borra
     * todo el registro, se detiene el seguimiento y la app vuelve a la
     * activación (NavGraph observa [UserPreferences.hasActivation]). La cola
     * de Room se conserva: sube al activar de nuevo con el mismo `assetID`; con
     * otro, queda retenida ([IngestSender.claimQueue]).
     */
    private suspend fun onActivationRejected() = withContext(NonCancellable) {
        // Con un viaje o seguimiento en curso, o un SOS reciente sin enviar,
        // no se borra nada: un 401 pasajero no puede dejar al conductor sin
        // seguimiento ni botón SOS. Sigue con el aviso ámbar y el borrado se
        // hace en el próximo /auth sin viaje (al terminarlo o al abrir la app).
        if (prefs.isDeviceActivated() && isBusy()) {
            Log.w(TAG, "/auth rechazó el código con un viaje o SOS en curso: se posterga el borrado")
            authEventBus.notifyCredentialWarning()
            return@withContext
        }
        if (prefs.isDeviceActivated()) {
            Log.w(TAG, "/auth rechazó el código: se borra el registro y se vuelve a la activación")
            prefs.clearDevice()
            prefs.setActivationRevokedNotice(true)
            authEventBus.notifyAccessRevoked()
        } else {
            prefs.clearActivationId()
        }
    }

    /**
     * Sesión nueva. La primera vez, las filas pendientes de una identidad
     * 1.1.x quedan con su patente y su DNI y suben con el Bearer.
     */
    private suspend fun onSession(session: ServerSession.Session) = withContext(NonCancellable) {
        val legacy = prefs.snapshot()?.takeIf { !it.deviceActivated }
        if (legacy != null) {
            // 1.3.0: la key compartida de 1.1.x no se manda al servidor nuevo
            // (no la usa y quedaría en sus registros). Las filas quedan con su
            // patente y su DNI y suben con el Bearer.
            if (legacy.plate.isNotBlank()) {
                locationDao.backfillLegacy(legacy.plate, legacy.documentId)
                eventDao.backfillLegacy(legacy.plate, legacy.documentId)
                attachmentDao.backfillLegacy(legacy.plate, legacy.documentId)
            }
        }
        prefs.saveSession(session.token, session.name, session.driverId, session.profile)
        session.config?.let { prefs.saveOperationalConfig(it) }
        session.photoBase64?.let { b64 ->
            val bytes = runCatching { java.util.Base64.getMimeDecoder().decode(b64.substringAfter("base64,")) }.getOrNull()
            if (bytes != null && bytes.isNotEmpty() && DriverPhoto.save(context, bytes)) {
                prefs.setDriverPhotoAt(System.currentTimeMillis())
            }
        }
        if (legacy != null) prefs.clearLegacyIdentity()
        // Lo que quedó en cola sale con la sesión nueva (R3).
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
                res.code() == 404 -> {
                    if (HttpContract.isContract404(404, res.errorBody()?.string())) {
                        RedeemResult.Failed("Código inválido o vencido")
                    } else if (com.rusertech.mobile.BuildConfig.DEBUG) {
                        // Solo APK de prueba: el servidor todavía no tiene el
                        // canje de códigos. Arranca un seguimiento libre local
                        // para probar la ingesta. La release nunca entra acá.
                        Log.w(TAG, "DEBUG: servidor sin canje de códigos, seguimiento libre de prueba")
                        prefs.setAuthorization(
                            LocalAuthorization(
                                id = LOCAL_TEST_AUTH_PREFIX + java.util.UUID.randomUUID(),
                                plate = "",
                                operationType = "free",
                                profile = prefs.driverProfile.first(),
                                tripId = null
                            )
                        )
                        prefs.clearActiveTrip()
                        prefs.setDriverState(null)
                        RedeemResult.Started(needsTripCreation = false)
                    } else {
                        // Ruta inexistente: el servidor todavía no tiene el método.
                        RedeemResult.Failed("El servidor todavía no habilita los viajes. Avisá al operador.")
                    }
                }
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
        // Autorización de prueba local (APK debug): no existe en el servidor.
        if (id.startsWith(LOCAL_TEST_AUTH_PREFIX)) {
            prefs.setPendingAuthClose(null)
            return true
        }
        return try {
            val res = tripAuthApi.close(id, CloseAuthorizationRequest(Instant.ofEpochMilli(closedAt).toString()))
            val errText = res.errorBody()?.string()
            lastCloseCode = res.code()
            when {
                // 200 = cerrada; 409 = ya estaba cerrada; 404 del contrato = no
                // existe o es de otro teléfono. Un 404 sin el cuerpo de error es
                // una ruta que el servidor todavía no tiene: se reintenta.
                res.isSuccessful || res.code() == 409 || HttpContract.isContract404(res.code(), errText) -> {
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
            // Si mientras tanto /auth rechazó el código y se borró el registro,
            // la respuesta (pedida con el token viejo) ya no se aplica.
            if (!prefs.isDeviceActivated()) return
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
