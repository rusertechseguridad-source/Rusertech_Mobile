package com.rusertech.mobile.data.repository

import android.content.Context
import androidx.work.WorkManager
import com.rusertech.mobile.BuildConfig
import com.rusertech.mobile.data.local.db.AttachmentDao
import com.rusertech.mobile.data.local.db.EventDao
import com.rusertech.mobile.data.local.db.LocationDao
import com.rusertech.mobile.data.local.prefs.UserPreferences
import com.rusertech.mobile.data.remote.api.AuthApi
import com.rusertech.mobile.data.remote.api.LoginRequest
import com.rusertech.mobile.data.remote.sync.SyncScheduler
import com.rusertech.mobile.domain.model.UserIdentity
import com.rusertech.mobile.util.NetworkUtil
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class UserRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val prefs: UserPreferences,
    private val authApi: AuthApi,
    private val locationDao: LocationDao,
    private val eventDao: EventDao,
    private val attachmentDao: AttachmentDao,
    private val locationRepository: LocationRepository,
    private val eventRepository: EventRepository,
    private val attachmentRepository: AttachmentRepository,
    private val tripRepository: TripRepository,
    private val networkUtil: NetworkUtil
) {
    private companion object { const val TAG = "UserRepository" }
    val userIdentity: Flow<UserIdentity?> = prefs.userIdentity
    val isTracking: Flow<Boolean> = prefs.isTracking

    suspend fun saveIdentity(documentId: String, plate: String, activationCode: String, avlUserCode: String, apiKey: String) {
        prefs.saveIdentity(documentId, plate, activationCode, avlUserCode, apiKey)
    }

    /**
     * Login real contra el backend (FIX-1).
     *
     * Solo un 200 con API Key no vacía persiste la identidad: si el servidor
     * responde cualquier otra cosa, en DataStore no queda nada y el conductor
     * vuelve a ver la pantalla de registro.
     *
     * Los códigos HTTP se mapean a mensajes de usuario según §3.1 del spec.
     * El 401/403 de ESTE endpoint no llega a AuthEventBus: el AuthInterceptor
     * ignora el path de login (FIX-3). Un código mal tipeado muestra el error
     * en pantalla, no una notificación de "credenciales revocadas".
     */
    suspend fun login(documentId: String, plate: String, activationCode: String): Result<Unit> = try {
        val response = authApi.login(LoginRequest(documentId, plate, activationCode))

        if (response.isSuccessful) {
            val body = response.body()
            if (body == null || body.apiKey.isBlank()) {
                Result.failure(Exception("Respuesta inválida del servidor, intentá de nuevo"))
            } else {
                prefs.saveIdentity(documentId, plate, activationCode, body.avlUserCode, body.apiKey)
                // Configuración operativa por tenant: se guarda lo que vino
                // (puede ser null — el backend actual no la envía y la app
                // opera con los defaults locales de OperationalConfig).
                prefs.saveOperationalConfig(body.config)
                Result.success(Unit)
            }
        } else {
            // El errorBody retiene la conexión del pool de OkHttp: cerrarlo o
            // se filtra una conexión por cada login fallido.
            response.errorBody()?.close()
            Result.failure(Exception(messageForCode(response.code())))
        }
    } catch (e: IOException) {
        // Sin red, DNS caído, timeout: nunca es culpa de las credenciales.
        Result.failure(Exception("Sin conexión. Verificá tu internet e intentá de nuevo"))
    } catch (e: Exception) {
        Result.failure(e)
    }

    private fun messageForCode(code: Int): String = when {
        code == 401 -> "Código de activación inválido o expirado"
        code == 403 -> "Conductor o vehículo no asociado a este operador"
        code == 404 -> "Documento o patente no encontrados"
        code == 429 -> "Demasiados intentos, esperá unos minutos"
        code >= 500 -> "Error del servidor, intentá de nuevo"
        // 422 y cualquier otro 4xx: el backend rechazó los datos enviados.
        // No debería pasar con la validación de la pantalla, pero si pasa el
        // conductor tiene que ver algo accionable y no una pantalla muda.
        else -> "No se pudo validar el registro (error $code)"
    }

    suspend fun setTracking(active: Boolean) = prefs.setTracking(active)
    suspend fun snapshot(): UserIdentity? = prefs.snapshot()
    suspend fun isTrackingSnapshot(): Boolean = prefs.isTrackingSnapshot()

    /**
     * FIX-7 — Logout de la identidad 1.1.x.
     *
     * Desde la v7 cada fila guarda su patente y su DNI (R1): lo pendiente ya
     * no se atribuye a quien se active después, así que no se borra.
     *
     *  1. Último intento de sync si hay red — best effort, máximo ~10 s.
     *  2. Las filas sin patente quedan con la de esta sesión.
     *  3. Cancelación de los works periódicos (ya no hay identidad que usar).
     */
    // NonCancellable: el logout lo lanza un viewModelScope que muere al
    // navegar. Sin esto, el cierre podría quedar por la mitad (identidad
    // borrada con filas todavía sin patente).
    suspend fun logout() = withContext(NonCancellable) {
        val identity = prefs.snapshot()
        // 1.2.0: con el teléfono activado (o sin identidad 1.1.x) la cola NO se
        // purga: es de este teléfono y sube con su credencial (R3), aunque
        // esté suspendido. Solo la identidad compartida 1.1.x lo necesita.
        if (identity == null || identity.deviceActivated) return@withContext

        // 1) Best effort: empujar lo pendiente antes de perder la identidad.
        //    El cierre de viaje pendiente va PRIMERO (I3): si se purga sin
        //    enviarse, el viaje queda in_progress en el servidor para siempre
        //    y el próximo viaje del vehículo lo adoptaría vía 409.
        if (identity != null && identity.canSync && networkUtil.isOnline()) {
            withTimeoutOrNull(10_000L) {
                runCatching { tripRepository.retryPendingTripClose(identity) }
                runCatching { eventRepository.syncPending(identity) }
                runCatching { locationRepository.syncPending(identity) }
                runCatching { attachmentRepository.syncPending(identity) }
            }
        }
        // Si aun así quedó sin cerrar, dejarlo en el log: el operador lo
        // cierra desde la base. El id del viaje solo se escribe en debug: los
        // logs de release no llevan datos de la sesión (P-9).
        prefs.pendingTripCloseSnapshot()?.let { tripId ->
            android.util.Log.e(TAG, "Logout con un viaje sin cerrar en el backend")
            if (BuildConfig.DEBUG) android.util.Log.d(TAG, "Viaje sin cerrar: tripId=$tripId")
        }

        // 2) 1.2.0: lo pendiente NO se borra. Cada fila queda con la patente
        //    y el DNI de esta sesión (R1) y sube cuando se active el teléfono,
        //    sin atribuírsela a otro conductor. Solo se descartan los
        //    originales de cámara (no están en la cola).
        if (identity.plate.isNotBlank()) {
            locationDao.backfillLegacy(identity.plate, identity.documentId)
            eventDao.backfillLegacy(identity.plate, identity.documentId)
            attachmentDao.backfillLegacy(identity.plate, identity.documentId)
        }
        runCatching { File(context.cacheDir, "cargo_photos").deleteRecursively() }

        // 3) Sin identidad no hay nada que sincronizar.
        val wm = WorkManager.getInstance(context)
        wm.cancelUniqueWork("rusertech_sync")
        wm.cancelUniqueWork(SyncScheduler.SYNC_NOW_WORK)
        wm.cancelUniqueWork("rusertech_attachment_sync")

        prefs.clear()
    }
}
