package com.rusertech.mobile.ui.tracking

import android.content.Context
import android.content.Intent
import android.location.Geocoder
import android.location.Location
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rusertech.mobile.data.local.prefs.UserPreferences
import com.rusertech.mobile.data.remote.api.MapApi
import com.rusertech.mobile.data.repository.EventRepository
import com.rusertech.mobile.data.repository.LocationRepository
import com.rusertech.mobile.data.repository.SosRepository
import com.rusertech.mobile.data.repository.TripRepository
import com.rusertech.mobile.data.repository.UserRepository
import com.rusertech.mobile.domain.model.DriverState
import com.rusertech.mobile.service.TrackingService
import com.rusertech.mobile.util.Countdown
import com.rusertech.mobile.util.NetworkUtil
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import com.rusertech.mobile.ui.common.sosFeedbackMs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import javax.inject.Inject

@HiltViewModel
class TrackingViewModel @Inject constructor(
    private val userRepository: UserRepository,
    private val locationRepository: LocationRepository,
    private val tripRepository: TripRepository,
    private val eventRepository: EventRepository,
    private val prefs: UserPreferences,
    private val networkUtil: NetworkUtil,
    private val mapApi: MapApi,
    private val sosRepository: SosRepository,
    private val deviceRepository: com.rusertech.mobile.data.repository.DeviceRepository,
    @ApplicationContext private val context: Context
) : ViewModel() {
    val userIdentity = userRepository.userIdentity
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val activeTrip = prefs.activeTrip
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    val driverName = prefs.driverName
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val driverPhotoAt = prefs.driverPhotoAt
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    /** Perfil de custodia: el SOS no muestra nada en pantalla (docs/PERFILES.md). */
    val isCustody = prefs.driverProfile.map { it == "custody" }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    /** 1.2.0: hay un código de seguimiento libre canjeado. */
    val freeAuthorization = prefs.authorization
        .map { it?.isFree == true }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    // FIX-10: estado operativo del conductor, siempre visible en la pantalla.
    // null (sin declarar) se muestra como "En viaje".
    val driverState = prefs.driverState
        .map { DriverState.fromValue(it) ?: DriverState.EN_ROUTE }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), DriverState.EN_ROUTE)

    val isTracking = TrackingService.isRunning
    // C1: intención de trackear persistida en DataStore. Si es true pero el
    // servicio no corre (reboot sin permiso de background → notificación),
    // la pantalla reanuda sola al pasar a foreground.
    val trackingIntended = userRepository.isTracking
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)
    val lastLocation = TrackingService.lastLocation
    val accessRevoked = TrackingService.accessRevoked  // Sección 10.1 — 403
    val credentialWarning = TrackingService.credentialWarning  // Sección 10.1 — 401
    // Valor inicial real: con false, al abrir la pantalla con red se verían
    // por un instante los avisos de "sin red".
    val isOnline = networkUtil.isOnlineFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), networkUtil.isOnline())
    val pendingCount = locationRepository.getUnsyncedCount()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    /**
     * P-34: hora de creación del evento con posición (SOS incluido) más viejo
     * que sigue guardado sin enviar; null si no hay ninguno.
     */
    val oldestUnsentAt = eventRepository.observeOldestUnsent()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    // P-34: un evento salió atrasado justo después de que el conductor abrió
    // la app (ver EventRepository.noteLateDelivery). Vigente 24 h o hasta
    // que el conductor cierre el aviso.
    val lateDelivery = prefs.lateDeliveryAt
        .map { at -> at != null && System.currentTimeMillis() - at < LATE_DELIVERY_NOTICE_MS }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    // P-34: el último envío de eventos fue rechazado por la clave (401/403).
    // Persistido: los avisos del servicio viven en memoria y se pierden si el
    // sistema cierra la app.
    val eventSyncAuthFailed = prefs.eventSyncAuthFailed
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    fun dismissLateDelivery() {
        viewModelScope.launch { prefs.setLateDeliveryAt(null) }
    }

    /** Seguimiento cortado por un reinicio del teléfono. Vigente 24 h o hasta cerrarlo. */
    val rebootCut = prefs.rebootCut
        .map { cut -> cut?.takeIf { System.currentTimeMillis() - it.to < LATE_DELIVERY_NOTICE_MS } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    fun dismissRebootCut() {
        viewModelScope.launch { prefs.setRebootCut(null) }
    }

    /** Segundos para el próximo registro (TGEN); null sin seguimiento. */
    fun recordCountdown(): Int? = TrackingService.nextRecordAt.value
        ?.let { Countdown.secondsLeft(it, android.os.SystemClock.elapsedRealtime()) }

    /** Segundos para el próximo despacho (TDESP); null sin seguimiento. */
    fun dispatchCountdown(): Int? {
        if (TrackingService.nextRecordAt.value == null) return null
        val now = android.os.SystemClock.elapsedRealtime()
        return Countdown.secondsLeft(locationRepository.nextDispatchAt(now), now)
    }

    /** Segundos desde la última posición recibida; null si no hubo. */
    fun fixAgeSeconds(): Long? = TrackingService.lastFixAgeSeconds()

    // Ubicación del sistema activada o no. Se revisa cada 5 s mientras la
    // pantalla está visible: con la ubicación apagada no llega ningún fix y
    // el conductor tiene que saberlo, no ver solo "Buscando señal".
    val locationEnabled = kotlinx.coroutines.flow.flow {
        val lm = context.getSystemService(android.location.LocationManager::class.java)
        while (true) {
            emit(lm == null || androidx.core.location.LocationManagerCompat.isLocationEnabled(lm))
            delay(5_000)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), true)

    /** SOS sin ubicación, sin enviar o ya enviado; null = ninguno. */
    val sosWithoutPosition = eventRepository.observeSosWithoutPosition()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    // Confirmación breve en el botón de pánico de la pantalla principal.
    private val _sosResult = MutableStateFlow<SosRepository.Result?>(null)
    val sosResult = _sosResult.asStateFlow()
    // Un segundo SOS reemplaza la confirmación del primero sin que el
    // temporizador viejo la borre antes de tiempo.
    private var sosFeedbackJob: Job? = null

    /**
     * Botón de pánico de la pantalla principal. Funciona con o sin viaje y con
     * el seguimiento detenido: el evento se guarda primero en el teléfono y
     * sale apenas hay red.
     *
     * @param silent sin vibración ni confirmación en pantalla. Por defecto,
     *   según el perfil: en custodia es siempre silencioso (docs/PERFILES.md).
     */
    fun fireSos(silent: Boolean? = null) {
        viewModelScope.launch {
            val silent = silent ?: prefs.isCustodyProfile()
            val result = sosRepository.fire(silent)
            if (result == SosRepository.Result.NO_IDENTITY || silent) return@launch
            sosFeedbackJob?.cancel()
            sosFeedbackJob = viewModelScope.launch {
                _sosResult.value = result
                delay(sosFeedbackMs(result))
                _sosResult.value = null
            }
        }
    }

    /** Ver [SosRepository.retryQueuedSos]. */
    fun retryQueuedSos() {
        viewModelScope.launch {
            sosRepository.retryQueuedSos()
            // Un evento que quedó sin enviar (por ejemplo, el trabajo único
            // se rindió tras una caída larga del servidor) vuelve a agendarse
            // al volver a la app. KEEP: no pisa uno que ya esté en curso.
            if (eventRepository.hasUnsentEvents()) {
                com.rusertech.mobile.data.remote.sync.SyncScheduler.enqueueSyncNow(context)
            }
        }
    }

    fun startTracking() {
        context.startForegroundService(
            Intent(context, TrackingService::class.java).apply { action = TrackingService.ACTION_START }
        )
    }

    // Fix #5: stopService en vez de startService
    fun stopTracking() {
        context.startService(
            Intent(context, TrackingService::class.java).apply { action = TrackingService.ACTION_STOP }
        )
        context.stopService(Intent(context, TrackingService::class.java))
    }

    /**
     * FIX-10: el conductor declara su estado operativo desde el bottom sheet.
     * Cada transición persiste el estado en DataStore y emite el evento MOB_
     * correspondiente con la posición actual y el tripId si hay viaje.
     * Disponible también en Tracking Libre (los eventos van sin tripId).
     */
    fun declareState(newState: DriverState, metadata: Map<String, String> = emptyMap()) {
        viewModelScope.launch {
            val current = driverState.value
            if (newState == current) return@launch

            val identity = userIdentity.value ?: return@launch
            prefs.setDriverState(newState.value)

            // Sin fix de GPS se pasa null: EventRepository usa la última
            // posición conocida (staleLocation) o sale sin ubicación.
            // B6: el detalle (p. ej. lugar de la parada sanitaria) viaja en
            // metadata — el diccionario de códigos MOB_ no crece.
            // A1: fix reciente o null (el evento sale como posición vieja).
            val location = TrackingService.freshLocation()
            eventRepository.createEvent(
                type = newState.transitionEvent,
                identity = identity,
                latitude = location?.latitude,
                longitude = location?.longitude,
                metadata = metadata,
                tripId = activeTrip.value?.tripId
            )
        }
    }

    // B4: distancia acumulada de la sesión (metros), desde el servicio.
    val sessionDistanceM = TrackingService.sessionDistanceM

    // ------------------------------------------------------------------
    // Dirección legible de la posición actual ("Ubicación actual").
    // ------------------------------------------------------------------

    private companion object {
        const val TAG = "TrackingViewModel"
        // Tiempo que quedan a la vista los avisos de algo que ya pasó.
        const val LATE_DELIVERY_NOTICE_MS = 24 * 3_600_000L
        // Re-resolver solo si el vehículo se movió más que esto: la dirección
        // no cambia cada 10 m y cada resolución cuesta red o CPU.
        const val ADDRESS_REFRESH_DISPLACEMENT_M = 200f
        // Separación mínima entre INTENTOS, haya éxito o fallo. Con el
        // Geocoder nativo ausente, cada intento puede terminar en Nominatim:
        // sin este techo, un vehículo en ruta resolvería cada ~8 s (200 m a
        // 90 km/h) y ese volumen sostenido termina en ban de IP. Techo
        // resultante: ≤60 llamadas/hora.
        const val ADDRESS_MIN_ATTEMPT_SPACING_MS = 60_000L
        // Nominatim banea IPs que superan ~1 req/s: separación mínima dura
        // entre llamadas al fallback.
        const val NOMINATIM_MIN_SPACING_MS = 1_100L
    }

    private val _currentAddress = MutableStateFlow<String?>(null)
    /** Dirección legible de la última posición, o null → la UI muestra coordenadas. */
    val currentAddress = _currentAddress.asStateFlow()

    private var addressResolvedFor: Location? = null
    private var addressAttemptAt = 0L
    private var addressResolving = false
    private var lastNominatimAt = 0L

    init {
        viewModelScope.launch {
            TrackingService.lastLocation.collect { loc ->
                if (loc != null) maybeResolveAddress(loc)
            }
        }
    }

    /**
     * Resuelve la dirección con el Geocoder NATIVO de Android (sin costo de
     * cuota) y usa Nominatim /reverse solo como fallback espaciado — el
     * volumen de un tracking (un fix cada 5 s) contra Nominatim directo
     * termina en ban de IP. Cache por desplazamiento: se re-resuelve recién
     * al moverse ADDRESS_REFRESH_DISPLACEMENT_M. Todo fuera del hilo
     * principal; el fallo es silencioso (la UI cae a coordenadas).
     */
    private fun maybeResolveAddress(loc: Location) {
        if (addressResolving) return
        val now = System.currentTimeMillis()
        val resolvedFor = addressResolvedFor
        val movedEnough = resolvedFor == null ||
            resolvedFor.distanceTo(loc) >= ADDRESS_REFRESH_DISPLACEMENT_M
        if (!movedEnough) return
        if (now - addressAttemptAt < ADDRESS_MIN_ATTEMPT_SPACING_MS) return

        addressResolving = true
        addressAttemptAt = now
        viewModelScope.launch {
            val address = resolveAddress(loc)
            if (address != null) {
                _currentAddress.value = address
                addressResolvedFor = loc
            }
            addressResolving = false
        }
    }

    private suspend fun resolveAddress(loc: Location): String? = withContext(Dispatchers.IO) {
        // 1) Geocoder nativo. La variante síncrona está deprecada en API 33 a
        //    favor del listener, pero sigue funcionando en todas las versiones
        //    y acá ya corre en IO — el motivo de la deprecación (bloquear el
        //    main) no aplica.
        val native = runCatching {
            if (Geocoder.isPresent()) {
                @Suppress("DEPRECATION")
                Geocoder(context, Locale.getDefault())
                    .getFromLocation(loc.latitude, loc.longitude, 1)
                    ?.firstOrNull()
                    ?.let { a ->
                        val street = listOfNotNull(a.thoroughfare, a.subThoroughfare)
                            .joinToString(" ").ifBlank { null }
                        // País solo en cruce de frontera: en operación
                        // doméstica es ruido permanente; fuera del país del
                        // tenant (bloque MARCA de strings.xml) es el dato
                        // más importante de la dirección.
                        val tenantCountry = context
                            .getString(com.rusertech.mobile.R.string.tenant_country_code)
                            .trim()
                        val country = a.countryCode
                            ?.takeIf { tenantCountry.isNotBlank() && !it.equals(tenantCountry, ignoreCase = true) }
                            ?.let { a.countryName ?: it }
                        listOfNotNull(street, a.subLocality, a.locality, country)
                            .distinct().joinToString(", ").ifBlank { null }
                            ?: a.getAddressLine(0)
                    }
            } else null
        }.getOrNull()
        if (native != null) return@withContext native

        // 2) Fallback Nominatim, con separación mínima dura entre llamadas.
        val now = System.currentTimeMillis()
        if (now - lastNominatimAt < NOMINATIM_MIN_SPACING_MS) return@withContext null
        lastNominatimAt = now
        runCatching {
            mapApi.reverseNominatim(lat = loc.latitude, lon = loc.longitude)
                .display_name
                // display_name viene kilométrico (hasta país y CP): con los
                // tres primeros segmentos alcanza para orientar al conductor.
                .split(",").take(3).joinToString(",").trim().ifBlank { null }
        }.onFailure {
            android.util.Log.w(TAG, "Reverse geocoding falló (fallback Nominatim)", it)
        }.getOrNull()
    }

    fun completeTrip(onSuccess: () -> Unit) {
        viewModelScope.launch {
            val identity = userIdentity.value ?: return@launch
            val trip = activeTrip.value ?: return@launch

            stopTracking()

            // 1.2.0: con el teléfono activado se cierra la autorización (la
            // API finaliza el viaje). Offline-tolerante, igual que FIX-2.
            if (identity.deviceActivated) {
                deviceRepository.closeAuthorization()
                onSuccess()
                return@launch
            }

            // FIX-2: cierre offline-tolerante. El repositorio limpia el estado
            // local YA (ActiveTrip + driver_state) y, si la red falla, deja el
            // cierre en PENDING_TRIP_CLOSE para que SyncWorker lo reintente.
            tripRepository.completeTrip(identity, trip.tripId)
            onSuccess()
        }
    }

    /**
     * 1.2.0: terminar el seguimiento libre (o salir sin viaje) cierra la
     * autorización; para volver a trackear hace falta un código nuevo. No
     * borra la cola: sigue subiendo con la credencial del teléfono (R3).
     */
    fun endSession(onDone: () -> Unit) {
        stopTracking()
        viewModelScope.launch {
            deviceRepository.closeAuthorization()
            onDone()
        }
    }

    /**
     * 1.2.0: teléfono desactivado (403). Se borra la credencial para pedir la
     * activación de nuevo; la cola y el cierre pendiente se conservan.
     */
    fun reactivate(onDone: () -> Unit) {
        stopTracking()
        viewModelScope.launch {
            prefs.clearDevice()
            onDone()
        }
    }

    fun logout() {
        stopTracking()
        viewModelScope.launch { userRepository.logout() }
    }
}
