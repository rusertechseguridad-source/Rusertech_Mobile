package com.rusertech.mobile.data.local.prefs

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.rusertech.mobile.data.remote.api.OperationalConfigDto
import com.rusertech.mobile.domain.model.OperationalConfig
import com.rusertech.mobile.domain.model.UserIdentity
import com.rusertech.mobile.util.SecureStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.CancellationException
import com.rusertech.mobile.data.local.db.ConfigDao
import com.rusertech.mobile.data.local.db.ConfigEntity
import androidx.datastore.preferences.core.Preferences
import javax.inject.Inject
import javax.inject.Singleton

private val Context.dataStore by preferencesDataStore(name = "rusertech_prefs")

@Singleton
class UserPreferences @Inject constructor(
    @ApplicationContext private val context: Context,
    private val configDao: ConfigDao
) {
    private object Keys {
        val DOCUMENT_ID = stringPreferencesKey("document_id")
        val PLATE = stringPreferencesKey("plate")
        val ACTIVATION_CODE = stringPreferencesKey("activation_code")
        val AVL_USER_CODE = stringPreferencesKey("avl_user_code")
        val API_KEY = stringPreferencesKey("api_key")
        val IS_TRACKING = booleanPreferencesKey("is_tracking")
        val TRIP_ID = stringPreferencesKey("trip_id")
        val TRIP_ORIGIN = stringPreferencesKey("trip_origin")
        val TRIP_DESTINATION = stringPreferencesKey("trip_destination")
        val TRIP_CARGO = stringPreferencesKey("trip_cargo")
        val TRIP_STARTED_AT = androidx.datastore.preferences.core.longPreferencesKey("trip_started_at")
        // FIX-2: cierre de viaje pendiente de confirmar contra el backend
        // (el conductor terminó offline; SyncWorker reintenta hasta 2xx/404/409).
        val PENDING_TRIP_CLOSE = stringPreferencesKey("pending_trip_close")
        // FIX-10: estado operativo del conductor (en_route / stopped_*).
        // Sobrevive a reinicios y reboots.
        val DRIVER_STATE = stringPreferencesKey("driver_state")
        // Reinicio del teléfono con un seguimiento en curso (ver RebootWatch).
        val TRACKED_BOOT = intPreferencesKey("tracked_boot")
        val NOTIFIED_BOOT = intPreferencesKey("notified_boot")
        val REBOOT_CUT_FROM = androidx.datastore.preferences.core.longPreferencesKey("reboot_cut_from")
        val REBOOT_CUT_TO = androidx.datastore.preferences.core.longPreferencesKey("reboot_cut_to")
        val REBOOT_CUT_BLOCKED = booleanPreferencesKey("reboot_cut_blocked")
        // P-34: el último envío de eventos fue rechazado por la clave (401 o
        // 403). Persistido: sobrevive a que el sistema cierre la app.
        val EVENT_SYNC_AUTH_FAILED = booleanPreferencesKey("event_sync_auth_failed")
        // P-34: hora en que salió un evento atrasado justo después de que el
        // conductor abrió la app (prueba de que el sistema la había cerrado).
        val LATE_DELIVERY_AT = androidx.datastore.preferences.core.longPreferencesKey("late_delivery_at")
        // Cierre de sesión de rastro: al detener el tracking, el mapa deja de
        // dibujar todo lo anterior a este instante. Solo presentación local.
        val TRAIL_CLEARED_AT = androidx.datastore.preferences.core.longPreferencesKey("trail_cleared_at")
        // Configuración operativa remota (llega en el login, por tenant).
        // Solo se guardan los valores que el backend envió; lo ausente se
        // resuelve con los defaults de OperationalConfig al leer.
        val OP_STOP_THRESHOLD_MIN = intPreferencesKey("op_stop_threshold_minutes")
        val OP_INTERVAL_MOVING_S = intPreferencesKey("op_interval_moving_seconds")
        val OP_INTERVAL_IDLE_S = intPreferencesKey("op_interval_idle_seconds")
        val OP_MIN_DISPLACEMENT_M = floatPreferencesKey("op_min_displacement_meters")
        val OP_MAX_ACCURACY_M = floatPreferencesKey("op_max_accuracy_meters")
        val OP_AUTO_RESUME_MIN = intPreferencesKey("op_auto_resume_minutes")

        // App 1.2.0: activación por teléfono y autorización por viaje.
        // El DNI del conductor activado reutiliza DOCUMENT_ID.
        val INSTALLATION_ID = stringPreferencesKey("installation_id")
        val ACTIVATION_REQUEST_ID = stringPreferencesKey("activation_request_id")
        // Credencial del teléfono cifrada con Android Keystore (SecureStore).
        // Hasta la v7 de la base estaba acá; hoy, en la tabla `config`.
        val DEVICE_TOKEN_ENC = stringPreferencesKey("device_token_enc")
        /** Hay token / código en la tabla `config`: los flujos de la pantalla miran esto. */
        val HAS_TOKEN = booleanPreferencesKey("has_token")
        val HAS_ACTIVATION = booleanPreferencesKey("has_activation")
        val LAST_FOREIGN_POSITION = androidx.datastore.preferences.core.longPreferencesKey("last_foreign_position")
        val DRIVER_NAME = stringPreferencesKey("driver_name")
        val AUTH_ID = stringPreferencesKey("auth_id")
        val AUTH_PLATE = stringPreferencesKey("auth_plate")
        val AUTH_TYPE = stringPreferencesKey("auth_type")
        val AUTH_PROFILE = stringPreferencesKey("auth_profile")
        val AUTH_TRIP_ID = stringPreferencesKey("auth_trip_id")
        // Cierre de autorización sin confirmar: "authorizationId|epochMillis".
        val PENDING_AUTH_CLOSE = stringPreferencesKey("pending_auth_close")

        // 1.3.0: registro en el servidor propio. El código de activación se
        // guarda cifrado: con el ID de instalación arma la credencial de /auth.
        val ACTIVATION_ID_ENC = stringPreferencesKey("activation_id_enc")
        val DRIVER_ID = stringPreferencesKey("driver_id")
        /**
         * `assetID` que devuelve el 201 de /activate: segunda clave que el
         * servidor genera al activar. Cifrado con Keystore, como el código.
         */
        val ASSET_ID_ENC = stringPreferencesKey("asset_id_enc")
        /** El servidor rechazó el código (401 de /auth): aviso en la activación. */
        val ACTIVATION_REVOKED = androidx.datastore.preferences.core.booleanPreferencesKey("activation_revoked")
        /** "truck" o "custody", según lo cargado en la base para el conductor. */
        val DRIVER_PROFILE = stringPreferencesKey("driver_profile")
        /** Momento en que se guardó la foto del conductor (refresca la pantalla). */
        val DRIVER_PHOTO_AT = androidx.datastore.preferences.core.longPreferencesKey("driver_photo_at")
        /** Último 200 de `/ingest` (métricas). */
        val LAST_INGEST_OK_AT = androidx.datastore.preferences.core.longPreferencesKey("last_ingest_ok_at")
        /** Medidor de datos: última lectura del contador del sistema y acumulados. */
        val DATA_LAST_RAW = androidx.datastore.preferences.core.longPreferencesKey("data_last_raw")
        val DATA_TOTAL = androidx.datastore.preferences.core.longPreferencesKey("data_total")
        val DATA_RUN_KEY = stringPreferencesKey("data_run_key")
        val DATA_RUN = androidx.datastore.preferences.core.longPreferencesKey("data_run")
    }

    companion object {
        /** Nombres en la tabla `config` (valores cifrados con [SecureStore]). */
        private const val CONFIG_ACTIVATION_ID = "activationID"
        private const val CONFIG_ASSET_ID = "assetID"
        private const val CONFIG_TOKEN = "token"

        /** avl_user compartido de ingesta mobile (User_avl del payload). */
        const val MOBILE_AVL_USER_CODE = "Rusertech_Mobile"
    }

    // ------------------------------------------------------------------
    // Credenciales: código de activación, assetID y token, cifrados en la
    // tabla `config`. DataStore solo guarda si están ([Keys.HAS_TOKEN],
    // [Keys.HAS_ACTIVATION]), para que la identidad cambie en una sola
    // escritura.
    // ------------------------------------------------------------------
    private val credentialMutex = Mutex()
    @Volatile private var credentialsReady = false

    /**
     * Una vez por proceso, antes de tocar cualquier credencial:
     * - pasa a `config` lo que las versiones anteriores tenían en DataStore.
     *   Primero copia y después borra: si el proceso muere en el medio, se
     *   repite. El código de activación es de un solo uso, no se puede perder;
     * - acomoda las marcas de DataStore a lo que hay en `config`.
     */
    private suspend fun prepareCredentials() {
        if (credentialsReady) return
        credentialMutex.withLock {
            if (credentialsReady) return
            val old = context.dataStore.data.first()
            // Pair explícito: `clave to valor` arma una entrada de DataStore.
            val moves = listOf(
                Pair(Keys.ACTIVATION_ID_ENC, CONFIG_ACTIVATION_ID),
                Pair(Keys.ASSET_ID_ENC, CONFIG_ASSET_ID),
                Pair(Keys.DEVICE_TOKEN_ENC, CONFIG_TOKEN)
            )
            for ((key, name) in moves) old[key]?.let { configDao.put(ConfigEntity(name, it)) }
            val hasToken = configDao.get(CONFIG_TOKEN) != null
            val hasActivation = configDao.get(CONFIG_ACTIVATION_ID) != null
            val upToDate = moves.none { old[it.first] != null } &&
                (old[Keys.HAS_ACTIVATION] == true) == hasActivation &&
                (hasToken || old[Keys.HAS_TOKEN] != true)
            // La copia ya se confirmó en la base; esto la baja del todo al
            // disco antes de borrar el original. Si no se puede, sigue igual.
            if (moves.any { old[it.first] != null }) try {
                val busy = configDao.run(androidx.sqlite.db.SimpleSQLiteQuery("PRAGMA wal_checkpoint(FULL)"))
                if (busy != 0) android.util.Log.w("UserPreferences", "Base ocupada: copia sin bajar del todo al disco")
            } catch (e: android.database.SQLException) {
                android.util.Log.w("UserPreferences", "No se pudo bajar la copia al disco", e)
            }
            if (!upToDate) context.dataStore.edit { prefs ->
                val movedToken = prefs[Keys.DEVICE_TOKEN_ENC] != null
                moves.forEach { prefs.remove(it.first) }
                if (hasActivation) prefs[Keys.HAS_ACTIVATION] = true else prefs.remove(Keys.HAS_ACTIVATION)
                // Un token guardado sin su marca es un registro a medias: se
                // pide otro con /auth en vez de darlo por bueno.
                if (movedToken) prefs[Keys.HAS_TOKEN] = true
                else if (!hasToken) prefs.remove(Keys.HAS_TOKEN)
            }
            credentialsReady = true
        }
    }

    /** [prepareCredentials] para los flujos: si falla, siguen con lo que haya. */
    private suspend fun prepareCredentialsQuietly() {
        try {
            prepareCredentials()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.e("UserPreferences", "No se pudieron preparar las credenciales", e)
        }
    }

    private suspend fun putCredential(name: String, encrypted: String) {
        prepareCredentials()
        credentialMutex.withLock { configDao.put(ConfigEntity(name, encrypted)) }
    }

    /** Borra [name] solo si todavía vale [value]: no pisa uno recién guardado. */
    private suspend fun dropCredential(name: String, value: String): Boolean = credentialMutex.withLock {
        (configDao.get(name) == value).also { if (it) configDao.remove(listOf(name)) }
    }

    private suspend fun readCredential(name: String): String? {
        prepareCredentials()
        return configDao.get(name)
    }

    private fun hasToken(prefs: Preferences) =
        prefs[Keys.HAS_TOKEN] == true || prefs[Keys.DEVICE_TOKEN_ENC] != null

    // ------------------------------------------------------------------
    // Credencial del teléfono (Bearer). Cache en memoria para el
    // AuthInterceptor, que corre en los hilos de OkHttp.
    // ------------------------------------------------------------------
    @Volatile private var tokenCache: String? = null
    @Volatile private var tokenLoaded = false

    /**
     * Credencial en claro para el header Authorization, o null si el teléfono
     * no está activado. La primera lectura descifra lo guardado; nunca se
     * llama desde el hilo principal (solo desde el interceptor de OkHttp).
     */
    fun bearerToken(): String? {
        if (!tokenLoaded && android.os.Looper.myLooper() != android.os.Looper.getMainLooper()) {
            try {
                runBlocking(Dispatchers.IO) { loadToken() }
            } catch (e: android.database.SQLException) {
                // OkHttp solo tolera IOException: cualquier otra cierra la app.
                throw java.io.IOException("No se pudo leer la credencial", e)
            }
        }
        return tokenCache
    }

    /** Sube con cada credencial guardada o borrada: una carga vieja no la pisa. */
    @Volatile private var tokenGeneration = 0

    private suspend fun loadToken() = withContext(Dispatchers.IO) {
        val generation = tokenGeneration
        val enc = readCredential(CONFIG_TOKEN)
        if (enc == null) {
            if (generation == tokenGeneration) { tokenCache = null; tokenLoaded = true }
            return@withContext
        }
        when (val r = SecureStore.decrypt(enc)) {
            // Solo si sigue guardado el mismo: no revive uno recién borrado.
            is SecureStore.Decrypted.Ok -> credentialMutex.withLock {
                if (generation == tokenGeneration && configDao.get(CONFIG_TOKEN) == enc) {
                    tokenCache = r.plain; tokenLoaded = true
                }
            }
            SecureStore.Decrypted.Permanent -> {
                // La clave ya no existe: teléfono sin activar. Solo se borra si
                // sigue guardada la misma (no una credencial recién aprobada).
                android.util.Log.e("UserPreferences", "La credencial guardada no se puede leer: hay que activar de nuevo")
                if (dropCredential(CONFIG_TOKEN, enc)) context.dataStore.edit { it.remove(Keys.HAS_TOKEN) }
                if (generation == tokenGeneration) { tokenCache = null; tokenLoaded = true }
            }
            // Keystore ocupado: no se marca como cargada, el próximo pedido reintenta.
            SecureStore.Decrypted.Transient ->
                android.util.Log.w("UserPreferences", "Keystore no disponible por ahora; se reintenta")
        }
    }

    /** UUID de esta instalación (`fcmUser` de la activación), creado la primera vez. */
    suspend fun installationId(): String {
        context.dataStore.data.first()[Keys.INSTALLATION_ID]?.let { return it }
        val id = java.util.UUID.randomUUID().toString()
        var result = id
        context.dataStore.edit { prefs ->
            val existing = prefs[Keys.INSTALLATION_ID]
            if (existing != null) result = existing else prefs[Keys.INSTALLATION_ID] = id
        }
        return result
    }

    // ------------------------------------------------------------------
    // Código de activación (1.3.0)
    // ------------------------------------------------------------------

    /** true si el teléfono quedó registrado con un código (haya o no token). */
    suspend fun hasActivationId(): Boolean = readCredential(CONFIG_ACTIVATION_ID) != null

    /** Código guardado tras el 201 de /activate (o un 409 propio). */
    suspend fun saveActivationId(activationId: String) {
        val enc = withContext(Dispatchers.IO) { SecureStore.encrypt(activationId) }
        putCredential(CONFIG_ACTIVATION_ID, enc)
        context.dataStore.edit { it[Keys.HAS_ACTIVATION] = true; it.remove(Keys.ACTIVATION_REVOKED) }
    }

    /** true mientras haya un código de activación guardado. */
    val hasActivation: Flow<Boolean> = context.dataStore.data
        .map { it[Keys.HAS_ACTIVATION] == true || it[Keys.ACTIVATION_ID_ENC] != null }
        .distinctUntilChanged()
        .onStart { prepareCredentialsQuietly() }

    /** Aviso "el operador dio de baja esta activación" pendiente de mostrar. */
    suspend fun activationRevokedNotice(): Boolean = context.dataStore.data.first()[Keys.ACTIVATION_REVOKED] == true

    suspend fun setActivationRevokedNotice(on: Boolean) {
        context.dataStore.edit { if (on) it[Keys.ACTIVATION_REVOKED] = true else it.remove(Keys.ACTIVATION_REVOKED) }
    }

    /**
     * Código en claro para armar la credencial de /auth, o null si no hay o
     * el Keystore no lo puede leer ahora. Una pérdida permanente de la clave
     * lo borra: hay que activar de nuevo.
     */
    suspend fun activationId(): String? = withContext(Dispatchers.IO) {
        val enc = readCredential(CONFIG_ACTIVATION_ID) ?: return@withContext null
        when (val r = SecureStore.decrypt(enc)) {
            is SecureStore.Decrypted.Ok -> r.plain
            SecureStore.Decrypted.Permanent -> {
                android.util.Log.e("UserPreferences", "El código de activación guardado no se puede leer")
                if (dropCredential(CONFIG_ACTIVATION_ID, enc)) context.dataStore.edit { it.remove(Keys.HAS_ACTIVATION) }
                null
            }
            SecureStore.Decrypted.Transient -> null
        }
    }

    /** null lo borra: un registro nuevo sin assetID no hereda el anterior. */
    suspend fun saveAssetId(assetId: String?) {
        val enc = assetId?.let { withContext(Dispatchers.IO) { SecureStore.encrypt(it) } }
        if (enc != null) putCredential(CONFIG_ASSET_ID, enc) else removeCredentials(CONFIG_ASSET_ID)
        assetCache = assetId
    }

    private suspend fun removeCredentials(vararg names: String) {
        prepareCredentials()
        credentialMutex.withLock { configDao.remove(names.toList()) }
    }

    /**
     * false: activado, pero el servidor nunca le dio (o se perdió) el assetID.
     * Con el Keystore ocupado es true: el dato está, y no se le puede pedir
     * otro código al conductor por una falla pasajera.
     */
    suspend fun hasAssetId(): Boolean = withContext(Dispatchers.IO) {
        val enc = readCredential(CONFIG_ASSET_ID) ?: return@withContext false
        when (val r = SecureStore.decrypt(enc)) {
            is SecureStore.Decrypted.Ok -> r.plain.toLongOrNull() != null
            SecureStore.Decrypted.Permanent -> false
            SecureStore.Decrypted.Transient -> true
        }
    }

    /** Último id de posición de la activación anterior (0 = ninguna). */
    suspend fun lastForeignPositionId(): Long = context.dataStore.data.first()[Keys.LAST_FOREIGN_POSITION] ?: 0L

    suspend fun setLastForeignPositionId(id: Long) {
        context.dataStore.edit { it[Keys.LAST_FOREIGN_POSITION] = id }
    }

    /** assetID en claro: se usa en cada envío y descifrarlo pasa por el Keystore. */
    @Volatile private var assetCache: String? = null

    /** assetID en claro, o null si no hay o el Keystore no lo puede leer. */
    suspend fun assetId(): String? = withContext(Dispatchers.IO) {
        assetCache?.let { return@withContext it }
        val enc = readCredential(CONFIG_ASSET_ID) ?: return@withContext null
        val plain = (SecureStore.decrypt(enc) as? SecureStore.Decrypted.Ok)?.plain
        // Solo si sigue guardado el mismo: no revive uno recién borrado.
        if (plain != null) credentialMutex.withLock { if (configDao.get(CONFIG_ASSET_ID) == enc) assetCache = plain }
        plain
    }

    suspend fun clearActivationId() {
        assetCache = null
        removeCredentials(CONFIG_ACTIVATION_ID, CONFIG_ASSET_ID)
        assetCache = null
        context.dataStore.edit { it.remove(Keys.HAS_ACTIVATION) }
    }

    /** Sesión de /auth: token cifrado, nombre, id y perfil del conductor. */
    suspend fun saveSession(token: String, driverName: String, driverId: String, profile: String) {
        saveDeviceActivation(token, documentId = "", driverName = driverName)
        context.dataStore.edit { prefs ->
            if (driverId.isNotBlank()) prefs[Keys.DRIVER_ID] = driverId
            prefs[Keys.DRIVER_PROFILE] = profile
        }
    }

    val driverProfile: Flow<String> = context.dataStore.data.map { it[Keys.DRIVER_PROFILE] ?: "truck" }
        .distinctUntilChanged()

    suspend fun isCustodyProfile(): Boolean = driverProfile.first() == "custody"

    val driverPhotoAt: Flow<Long?> = context.dataStore.data.map { it[Keys.DRIVER_PHOTO_AT] }

    suspend fun setDriverPhotoAt(at: Long?) {
        context.dataStore.edit { if (at != null) it[Keys.DRIVER_PHOTO_AT] = at else it.remove(Keys.DRIVER_PHOTO_AT) }
    }

    /**
     * true si hay credencial guardada. Una falla pasajera del Keystore no la
     * da por perdida: solo la permanente la borra (ver [loadToken]).
     */
    suspend fun isDeviceActivated(): Boolean {
        prepareCredentials()
        if (!hasToken(context.dataStore.data.first())) return false
        if (!tokenLoaded) loadToken()
        return hasToken(context.dataStore.data.first()) && readCredential(CONFIG_TOKEN) != null
    }

    /** Activación aprobada: guarda la credencial cifrada y los datos del conductor. */
    suspend fun saveDeviceActivation(token: String, documentId: String, driverName: String) {
        val enc = withContext(Dispatchers.IO) { SecureStore.encrypt(token) }
        tokenGeneration++
        putCredential(CONFIG_TOKEN, enc)
        context.dataStore.edit { prefs ->
            prefs[Keys.HAS_TOKEN] = true
            if (documentId.isNotBlank()) prefs[Keys.DOCUMENT_ID] = documentId.trim()
            if (driverName.isNotBlank()) prefs[Keys.DRIVER_NAME] = driverName.trim()
        }
        tokenCache = token
        tokenLoaded = true
    }

    val driverName: Flow<String?> = context.dataStore.data.map { it[Keys.DRIVER_NAME] }

    /**
     * Teléfono dado de baja: se borra la credencial y la autorización. La cola
     * de Room NO se borra (sube después de reactivar, con la patente de cada
     * fila) y el cierre pendiente se conserva.
     */
    suspend fun clearDevice() {
        tokenGeneration++
        // Primero las credenciales: si el proceso muere en el medio, el próximo
        // arranque acomoda las marcas y la activación no revive.
        removeCredentials(CONFIG_ACTIVATION_ID, CONFIG_ASSET_ID, CONFIG_TOKEN)
        assetCache = null; tokenCache = null; tokenLoaded = true
        context.dataStore.edit { prefs ->
            listOf(
                Keys.HAS_TOKEN, Keys.HAS_ACTIVATION, Keys.DEVICE_TOKEN_ENC, Keys.ACTIVATION_REQUEST_ID, Keys.AUTH_ID, Keys.AUTH_PLATE,
                Keys.AUTH_TYPE, Keys.AUTH_PROFILE, Keys.AUTH_TRIP_ID,
                Keys.TRIP_ID, Keys.TRIP_ORIGIN, Keys.TRIP_DESTINATION, Keys.TRIP_CARGO,
                Keys.TRIP_STARTED_AT, Keys.DRIVER_STATE,
                Keys.ACTIVATION_ID_ENC, Keys.DRIVER_ID, Keys.DRIVER_PROFILE, Keys.DRIVER_PHOTO_AT,
                Keys.DRIVER_NAME, Keys.DOCUMENT_ID, Keys.ASSET_ID_ENC,
                Keys.REBOOT_CUT_FROM, Keys.REBOOT_CUT_TO, Keys.REBOOT_CUT_BLOCKED
            ).forEach { prefs.remove(it) }
            prefs[Keys.IS_TRACKING] = false
        }
        withContext(Dispatchers.IO) { com.rusertech.mobile.util.DriverPhoto.delete(context) }
        tokenCache = null
        tokenLoaded = true
    }

    /** El teléfono pasó a otro cliente: no hereda sus ajustes ni sus métricas. */
    suspend fun clearPreviousClient() {
        context.dataStore.edit { prefs ->
            listOf(
                Keys.OP_STOP_THRESHOLD_MIN, Keys.OP_INTERVAL_MOVING_S, Keys.OP_INTERVAL_IDLE_S,
                Keys.OP_MIN_DISPLACEMENT_M, Keys.OP_MAX_ACCURACY_M, Keys.OP_AUTO_RESUME_MIN,
                Keys.LAST_INGEST_OK_AT, Keys.LATE_DELIVERY_AT,
                Keys.REBOOT_CUT_FROM, Keys.REBOOT_CUT_TO, Keys.REBOOT_CUT_BLOCKED
            ).forEach { prefs.remove(it) }
        }
    }

    // ------------------------------------------------------------------
    // Autorización por viaje
    // ------------------------------------------------------------------

    val authorization: Flow<LocalAuthorization?> = context.dataStore.data.map { prefs ->
        val id = prefs[Keys.AUTH_ID] ?: return@map null
        LocalAuthorization(
            id = id,
            plate = prefs[Keys.AUTH_PLATE] ?: "",
            operationType = prefs[Keys.AUTH_TYPE] ?: "trip",
            profile = prefs[Keys.AUTH_PROFILE] ?: "truck",
            tripId = prefs[Keys.AUTH_TRIP_ID]
        )
    }

    suspend fun authorizationSnapshot(): LocalAuthorization? = authorization.first()

    suspend fun setAuthorization(auth: LocalAuthorization?) {
        context.dataStore.edit { prefs ->
            if (auth != null) {
                prefs[Keys.AUTH_ID] = auth.id
                prefs[Keys.AUTH_PLATE] = auth.plate.trim().uppercase()
                prefs[Keys.AUTH_TYPE] = auth.operationType
                prefs[Keys.AUTH_PROFILE] = auth.profile
                if (auth.tripId != null) prefs[Keys.AUTH_TRIP_ID] = auth.tripId else prefs.remove(Keys.AUTH_TRIP_ID)
            } else {
                listOf(Keys.AUTH_ID, Keys.AUTH_PLATE, Keys.AUTH_TYPE, Keys.AUTH_PROFILE, Keys.AUTH_TRIP_ID)
                    .forEach { prefs.remove(it) }
            }
        }
    }

    /**
     * Cierre local en una sola escritura: deja el cierre pendiente y borra la
     * autorización, el viaje y el estado. Si el proceso muere en el medio no
     * queda una autorización cerrada como si siguiera abierta. false si no
     * había autorización.
     */
    suspend fun closeAuthorizationLocally(closedAt: Long): Boolean {
        var closed = false
        context.dataStore.edit { prefs ->
            val id = prefs[Keys.AUTH_ID] ?: return@edit
            // El seguimiento de prueba no existe en el servidor: no hay qué cerrar.
            if (!id.startsWith(LOCAL_TEST_AUTH_PREFIX)) {
                prefs[Keys.PENDING_AUTH_CLOSE] = "$id|$closedAt"
            }
            listOf(
                Keys.AUTH_ID, Keys.AUTH_PLATE, Keys.AUTH_TYPE, Keys.AUTH_PROFILE, Keys.AUTH_TRIP_ID,
                Keys.TRIP_ID, Keys.TRIP_ORIGIN, Keys.TRIP_DESTINATION, Keys.TRIP_CARGO,
                Keys.TRIP_STARTED_AT, Keys.DRIVER_STATE
            ).forEach { prefs.remove(it) }
            closed = true
        }
        return closed
    }

    /** Cierre sin confirmar: id de la autorización y hora en que terminó el conductor. */
    suspend fun pendingAuthCloseSnapshot(): Pair<String, Long>? {
        val raw = context.dataStore.data.first()[Keys.PENDING_AUTH_CLOSE] ?: return null
        val parts = raw.split("|")
        return parts[0] to (parts.getOrNull(1)?.toLongOrNull() ?: System.currentTimeMillis())
    }

    /** Cierre confirmado. Solo si sigue pendiente el mismo: la respuesta pudo tardar. */
    suspend fun clearPendingAuthClose(authorizationId: String) {
        context.dataStore.edit {
            if (it[Keys.PENDING_AUTH_CLOSE]?.substringBefore('|') == authorizationId) it.remove(Keys.PENDING_AUTH_CLOSE)
        }
    }

    // ------------------------------------------------------------------
    // Identidad 1.1.x (migración)
    // ------------------------------------------------------------------

    /** Patente del login 1.1.x, si todavía está guardada. */
    suspend fun legacyPlate(): String? = context.dataStore.data.first()[Keys.PLATE]

    /** Borra la identidad 1.1.x (key compartida y patente del login). */
    suspend fun clearLegacyIdentity() {
        context.dataStore.edit { prefs ->
            listOf(Keys.PLATE, Keys.ACTIVATION_CODE, Keys.AVL_USER_CODE, Keys.API_KEY).forEach { prefs.remove(it) }
        }
    }

    val userIdentity: Flow<UserIdentity?> = context.dataStore.data.map { prefs ->
        val doc = prefs[Keys.DOCUMENT_ID]
        // Teléfono activado. Patente y autorización solo con un viaje
        // abierto; entre viajes la identidad sigue existiendo (la cola sube).
        // 1.3.0: /auth no trae el DNI; sin él, la fila lleva el id del
        // conductor en el servidor (P-84). La identidad no depende del DNI:
        // sin identidad el SOS no se guarda.
        if (hasToken(prefs)) {
            return@map UserIdentity(
                documentId = doc?.takeIf { it.isNotBlank() } ?: prefs[Keys.DRIVER_ID] ?: "",
                plate = prefs[Keys.AUTH_PLATE] ?: "",
                avlUserCode = MOBILE_AVL_USER_CODE,
                deviceActivated = true,
                authorizationId = prefs[Keys.AUTH_ID],
                freeTripId = if (prefs[Keys.AUTH_TYPE] == "free") prefs[Keys.AUTH_TRIP_ID] else null
            )
        }
        val plate = prefs[Keys.PLATE]
        val actCode = prefs[Keys.ACTIVATION_CODE] ?: ""
        val avlCode = prefs[Keys.AVL_USER_CODE] ?: ""
        val apiKey = prefs[Keys.API_KEY] ?: ""
        if (!doc.isNullOrBlank() && !plate.isNullOrBlank())
            UserIdentity(doc, plate, actCode, avlCode, apiKey) else null
    }.onStart { prepareCredentialsQuietly() }

    val isTracking: Flow<Boolean> = context.dataStore.data.map { prefs ->
        prefs[Keys.IS_TRACKING] ?: false
    }

    val activeTrip: Flow<ActiveTrip?> = context.dataStore.data.map { prefs ->
        val tripId = prefs[Keys.TRIP_ID]
        if (!tripId.isNullOrBlank()) {
            ActiveTrip(
                tripId = tripId,
                origin = prefs[Keys.TRIP_ORIGIN] ?: "",
                destination = prefs[Keys.TRIP_DESTINATION] ?: "",
                cargoType = prefs[Keys.TRIP_CARGO] ?: "",
                startedAt = prefs[Keys.TRIP_STARTED_AT] ?: 0L
            )
        } else null
    }

    suspend fun saveIdentity(documentId: String, plate: String, activationCode: String, avlUserCode: String, apiKey: String) {
        context.dataStore.edit { prefs ->
            prefs[Keys.DOCUMENT_ID] = documentId.trim()
            prefs[Keys.PLATE] = plate.trim().uppercase()
            prefs[Keys.ACTIVATION_CODE] = activationCode.trim().uppercase()
            prefs[Keys.AVL_USER_CODE] = avlUserCode.trim()
            prefs[Keys.API_KEY] = apiKey.trim()
        }
    }

    suspend fun setTracking(active: Boolean) {
        context.dataStore.edit { it[Keys.IS_TRACKING] = active }
    }

    suspend fun setActiveTrip(trip: ActiveTrip?) {
        context.dataStore.edit { prefs ->
            if (trip != null) {
                prefs[Keys.TRIP_ID] = trip.tripId
                prefs[Keys.TRIP_ORIGIN] = trip.origin
                prefs[Keys.TRIP_DESTINATION] = trip.destination
                prefs[Keys.TRIP_CARGO] = trip.cargoType
                prefs[Keys.TRIP_STARTED_AT] = trip.startedAt
            } else {
                prefs.remove(Keys.TRIP_ID)
                prefs.remove(Keys.TRIP_ORIGIN)
                prefs.remove(Keys.TRIP_DESTINATION)
                prefs.remove(Keys.TRIP_CARGO)
                prefs.remove(Keys.TRIP_STARTED_AT)
            }
        }
    }

    suspend fun clearActiveTrip() = setActiveTrip(null)

    // ------------------------------------------------------------------
    // FIX-2: cierre de viaje pendiente
    // ------------------------------------------------------------------

    suspend fun setPendingTripClose(tripId: String?) {
        context.dataStore.edit { prefs ->
            if (tripId != null) prefs[Keys.PENDING_TRIP_CLOSE] = tripId
            else prefs.remove(Keys.PENDING_TRIP_CLOSE)
        }
    }

    suspend fun pendingTripCloseSnapshot(): String? =
        context.dataStore.data.map { it[Keys.PENDING_TRIP_CLOSE] }.first()

    // ------------------------------------------------------------------
    // FIX-10: estado operativo del conductor
    // ------------------------------------------------------------------

    /** Valor crudo (en_route / stopped_*), null si no hay estado declarado. */
    val driverState: Flow<String?> = context.dataStore.data.map { it[Keys.DRIVER_STATE] }

    suspend fun setDriverState(state: String?) {
        context.dataStore.edit { prefs ->
            if (state != null) prefs[Keys.DRIVER_STATE] = state
            else prefs.remove(Keys.DRIVER_STATE)
        }
    }

    suspend fun driverStateSnapshot(): String? = driverState.first()

    // ------------------------------------------------------------------
    // Reinicio del teléfono con un seguimiento en curso
    // ------------------------------------------------------------------

    /** Número de arranque en el que se registró y último del que el sistema avisó. */
    data class BootMarks(val trackedBoot: Int?, val notifiedBoot: Int?)

    suspend fun bootMarks(): BootMarks =
        context.dataStore.data.first().let { BootMarks(it[Keys.TRACKED_BOOT], it[Keys.NOTIFIED_BOOT]) }

    suspend fun setTrackedBoot(boot: Int) {
        context.dataStore.edit { it[Keys.TRACKED_BOOT] = boot }
    }

    suspend fun setNotifiedBoot(boot: Int) {
        context.dataStore.edit { it[Keys.NOTIFIED_BOOT] = boot }
    }

    val rebootCut: Flow<com.rusertech.mobile.util.RebootCut?> = context.dataStore.data.map { prefs ->
        prefs[Keys.REBOOT_CUT_TO]?.let { com.rusertech.mobile.util.RebootCut(prefs[Keys.REBOOT_CUT_FROM], it, prefs[Keys.REBOOT_CUT_BLOCKED] ?: true) }
    }

    /** null borra la marca (el conductor cerró el aviso o ya dio el permiso). */
    suspend fun setRebootCut(cut: com.rusertech.mobile.util.RebootCut?) {
        context.dataStore.edit { prefs ->
            prefs.remove(Keys.REBOOT_CUT_FROM); prefs.remove(Keys.REBOOT_CUT_TO); prefs.remove(Keys.REBOOT_CUT_BLOCKED)
            if (cut != null) {
                prefs[Keys.REBOOT_CUT_TO] = cut.to
                prefs[Keys.REBOOT_CUT_BLOCKED] = cut.blocked
                cut.from?.let { prefs[Keys.REBOOT_CUT_FROM] = it }
            }
        }
    }

    val eventSyncAuthFailed: Flow<Boolean> =
        context.dataStore.data.map { it[Keys.EVENT_SYNC_AUTH_FAILED] ?: false }

    /** Sin cambio de valor, DataStore no reescribe el archivo. */
    suspend fun setEventSyncAuthFailed(failed: Boolean) {
        context.dataStore.edit {
            if (failed) it[Keys.EVENT_SYNC_AUTH_FAILED] = true else it.remove(Keys.EVENT_SYNC_AUTH_FAILED)
        }
    }

    val lateDeliveryAt: Flow<Long?> =
        context.dataStore.data.map { it[Keys.LATE_DELIVERY_AT] }

    /** null borra la marca (el conductor cerró el aviso). */
    suspend fun setLateDeliveryAt(at: Long?) {
        context.dataStore.edit {
            if (at != null) it[Keys.LATE_DELIVERY_AT] = at else it.remove(Keys.LATE_DELIVERY_AT)
        }
    }

    // ------------------------------------------------------------------
    // Métricas: último envío y datos consumidos
    // ------------------------------------------------------------------

    val lastIngestOkAt: Flow<Long?> = context.dataStore.data.map { it[Keys.LAST_INGEST_OK_AT] }

    suspend fun setLastIngestOkAt(at: Long) {
        context.dataStore.edit { it[Keys.LAST_INGEST_OK_AT] = at }
    }

    /** Bytes acumulados: (total desde la instalación, del recorrido [runKey]). */
    val dataUsage: Flow<Pair<Long, Long>> = context.dataStore.data.map {
        (it[Keys.DATA_TOTAL] ?: 0L) to (it[Keys.DATA_RUN] ?: 0L)
    }

    /**
     * Suma al medidor lo que el contador del sistema avanzó desde la última
     * lectura ([raw], bytes de la app desde el arranque del teléfono). Si el
     * contador bajó, el teléfono se reinició: cuenta desde cero. El
     * acumulado del recorrido vuelve a cero cuando cambia [runKey].
     */
    suspend fun addDataUsage(raw: Long, runKey: String) {
        val current = context.dataStore.data.first()
        if (current[Keys.DATA_LAST_RAW] == raw && current[Keys.DATA_RUN_KEY] == runKey) return
        context.dataStore.edit { p ->
            val last = p[Keys.DATA_LAST_RAW]
            val delta = when {
                last == null -> 0L
                raw >= last -> raw - last
                else -> raw
            }
            p[Keys.DATA_LAST_RAW] = raw
            p[Keys.DATA_TOTAL] = (p[Keys.DATA_TOTAL] ?: 0L) + delta
            if (p[Keys.DATA_RUN_KEY] != runKey) {
                p[Keys.DATA_RUN_KEY] = runKey
                p[Keys.DATA_RUN] = delta
            } else {
                p[Keys.DATA_RUN] = (p[Keys.DATA_RUN] ?: 0L) + delta
            }
        }
    }

    // ------------------------------------------------------------------
    // Cierre de sesión de rastro
    // ------------------------------------------------------------------

    /** Instante del último cierre de sesión de rastro (0 = nunca se cerró). */
    val trailClearedAt: Flow<Long> =
        context.dataStore.data.map { it[Keys.TRAIL_CLEARED_AT] ?: 0L }

    suspend fun setTrailClearedAt(timestamp: Long) {
        context.dataStore.edit { it[Keys.TRAIL_CLEARED_AT] = timestamp }
    }

    // ------------------------------------------------------------------
    // Configuración operativa remota
    // ------------------------------------------------------------------

    /**
     * Configuración operativa efectiva: lo que envió el backend en el último
     * login, completado con los defaults de [OperationalConfig] para todo lo
     * que no envió. Si nunca llegó nada, es exactamente el default completo.
     */
    val operationalConfig: Flow<OperationalConfig> = context.dataStore.data.map { prefs ->
        // Los defaults dependen del perfil (docs/PERFILES.md).
        val d = if (prefs[Keys.DRIVER_PROFILE] == "custody") OperationalConfig.CUSTODY else OperationalConfig()
        OperationalConfig(
            stopThresholdMinutes = prefs[Keys.OP_STOP_THRESHOLD_MIN] ?: d.stopThresholdMinutes,
            intervalMovingSeconds = prefs[Keys.OP_INTERVAL_MOVING_S] ?: d.intervalMovingSeconds,
            intervalIdleSeconds = prefs[Keys.OP_INTERVAL_IDLE_S] ?: d.intervalIdleSeconds,
            minDisplacementMeters = prefs[Keys.OP_MIN_DISPLACEMENT_M] ?: d.minDisplacementMeters,
            maxAccuracyMeters = prefs[Keys.OP_MAX_ACCURACY_M] ?: d.maxAccuracyMeters,
            autoResumeMinutes = prefs[Keys.OP_AUTO_RESUME_MIN] ?: d.autoResumeMinutes,
        )
    }

    suspend fun operationalConfigSnapshot(): OperationalConfig = operationalConfig.first()

    /**
     * Persiste la configuración recibida en el login. Cada login pisa la
     * anterior por completo: primero se borran todas las claves op_* y después
     * se guardan solo los campos presentes — así un campo que el backend dejó
     * de enviar vuelve al default en lugar de quedar congelado en un valor
     * viejo. Valores fuera de rango se descartan (queda el default): una fila
     * mal cargada en la base no puede dejar el tracking sin muestreo.
     */
    suspend fun saveOperationalConfig(dto: OperationalConfigDto?) {
        context.dataStore.edit { prefs ->
            prefs.remove(Keys.OP_STOP_THRESHOLD_MIN)
            prefs.remove(Keys.OP_INTERVAL_MOVING_S)
            prefs.remove(Keys.OP_INTERVAL_IDLE_S)
            prefs.remove(Keys.OP_MIN_DISPLACEMENT_M)
            prefs.remove(Keys.OP_MAX_ACCURACY_M)
            prefs.remove(Keys.OP_AUTO_RESUME_MIN)
            if (dto == null) return@edit
            dto.stopThresholdMinutes?.takeIf { it in 1..120 }
                ?.let { prefs[Keys.OP_STOP_THRESHOLD_MIN] = it }
            dto.intervalMovingSeconds?.takeIf { it in 1..300 }
                ?.let { prefs[Keys.OP_INTERVAL_MOVING_S] = it }
            dto.intervalIdleSeconds?.takeIf { it in 1..600 }
                ?.let { prefs[Keys.OP_INTERVAL_IDLE_S] = it }
            dto.minDisplacementMeters?.takeIf { it in 0f..500f }
                ?.let { prefs[Keys.OP_MIN_DISPLACEMENT_M] = it }
            dto.maxAccuracyMeters?.takeIf { it in 5f..1000f }
                ?.let { prefs[Keys.OP_MAX_ACCURACY_M] = it }
            dto.autoResumeMinutes?.takeIf { it in 1..60 }
                ?.let { prefs[Keys.OP_AUTO_RESUME_MIN] = it }
        }
    }

    suspend fun snapshot(): UserIdentity? = userIdentity.first()
    suspend fun isTrackingSnapshot(): Boolean = isTracking.first()

    suspend fun clear() {
        tokenGeneration++
        // Primero las credenciales: si el proceso muere en el medio, el próximo
        // arranque acomoda las marcas y la activación no revive.
        removeCredentials(CONFIG_ACTIVATION_ID, CONFIG_ASSET_ID, CONFIG_TOKEN)
        assetCache = null; tokenCache = null; tokenLoaded = true
        // La instalación conserva su id (es su identidad ante la activación).
        context.dataStore.edit { prefs ->
            val installation = prefs[Keys.INSTALLATION_ID]
            prefs.clear()
            if (installation != null) prefs[Keys.INSTALLATION_ID] = installation
        }
        tokenCache = null
        tokenLoaded = true
    }
}

data class ActiveTrip(
    val tripId: String,
    val origin: String,
    val destination: String,
    val cargoType: String,
    val startedAt: Long
)

/** Prefijo del seguimiento de prueba (solo APK debug): no existe en el servidor. */
const val LOCAL_TEST_AUTH_PREFIX = "local-test-"

/** Autorización abierta guardada en el teléfono (método 14 del contrato). */
data class LocalAuthorization(
    val id: String,
    val plate: String,
    /** "trip" o "free". */
    val operationType: String,
    /** "truck" o "custody". */
    val profile: String,
    val tripId: String?
) {
    val isFree: Boolean get() = operationType == "free"
}
