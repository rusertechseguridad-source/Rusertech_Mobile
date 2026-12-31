package com.rusertech.mobile.service

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.location.Location
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.work.*
import com.rusertech.mobile.MainActivity
import com.rusertech.mobile.R
import com.rusertech.mobile.data.local.prefs.UserPreferences
import com.rusertech.mobile.data.remote.api.AuthEventBus
import com.rusertech.mobile.data.remote.sync.AttachmentSyncWorker
import com.rusertech.mobile.data.remote.sync.SyncWorker
import com.rusertech.mobile.data.repository.EventRepository
import com.rusertech.mobile.data.repository.LocationRepository
import com.rusertech.mobile.domain.model.DriverState
import com.rusertech.mobile.domain.model.EventType
import com.rusertech.mobile.domain.model.LocationPoint
import com.rusertech.mobile.domain.model.OperationalConfig
import com.rusertech.mobile.domain.model.UserIdentity
import com.rusertech.mobile.util.BatteryUtil
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.TimeUnit
import javax.inject.Inject

@AndroidEntryPoint
class TrackingService : Service() {
    @Inject lateinit var locationManager: LocationManager
    @Inject lateinit var locationRepository: LocationRepository
    @Inject lateinit var eventRepository: EventRepository
    @Inject lateinit var userPreferences: UserPreferences
    @Inject lateinit var authEventBus: AuthEventBus
    @Inject lateinit var rebootWatch: RebootWatch
    // Scope de APLICACIÓN, independiente del serviceScope: garantiza que las
    // escrituras críticas sobrevivan a la cancelación del servicio.
    @Inject @com.rusertech.mobile.di.ApplicationScope lateinit var appScope: CoroutineScope

    private var serviceScope: CoroutineScope = newScope()
    private var identity: UserIdentity? = null
    private var collectJob: Job? = null
    private var authWatchJob: Job? = null
    private var authorizationWatchJob: Job? = null
    private var recordJob: Job? = null
    @Volatile private var stopping = false
    private var lastBatteryAlert = 0L
    // Configuración operativa vigente: snapshot tomado al INICIAR el tracking
    // (remota del último login o defaults locales). Un cambio de configuración
    // aplica en el próximo inicio, no en caliente — mantiene una sola fuente
    // de verdad durante toda la sesión de tracking.
    private var config = OperationalConfig()
    // Detección de paradas (FIX-10): una parada = un episodio.
    private var vehicleStoppedSince = 0L
    private var stopEventSent = false
    // true si el último fix de la parada en curso la encontró declarada: el
    // primer fix sin declaración reinicia el reloj del MOB_STOP.
    private var wasDeclared = false
    // Auto-resume (FIX-10): movimiento continuo con parada declarada.
    private var movingSince = 0L
    // I5: ancla del episodio de parada. Movimiento = velocidad ≥ umbral O
    // haberse alejado del ancla más que el radio — cubre fixes sin velocidad
    // (hasSpeed=false → speed 0.0) sin que el jitter de GPS estacionado
    // (que oscila alrededor del ancla, no se aleja) dispare falsos positivos.
    private var stopAnchor: Location? = null
    // Último punto del episodio de movimiento EN CURSO. Sobrevive a la
    // limpieza del ancla de parada: una vez iniciado el episodio (por señal
    // fuerte), el desplazamiento contra este punto lo SOSTIENE aunque los
    // fixes lleguen sin velocidad (hasSpeed=false, más de la mitad de un
    // turno real). Null = no hay episodio de movimiento.
    private var lastMovementPoint: Location? = null
    // Desplazamiento en ~30 s con umbral de VEHÍCULO: evidencia de que el
    // vehículo se mueve aunque los fixes lleguen sin velocidad. El umbral
    // está por encima de una caminata: el teléfono es del conductor, y que
    // camine (al baño, a la oficina de la terminal) no mueve el vehículo.
    private val vehicleWindow = MotionWindow(minDisplacementM = VEHICLE_WINDOW_DISPLACEMENT_M)
    // El fix anterior (distinto del actual) tenía velocidad válida de vehículo
    // (≥ VEHICLE_SPEED_MS), y su instante, para descartar fixes repetidos.
    private var previousFixVehicleSpeed = false
    private var previousFixElapsedNs = 0L
    // Primer fix con la parada declarada vigente: referencia del auto-resume
    // por distancia. Null sin parada declarada.
    private var declaredStopAnchor: Location? = null
    // Filtro de persistencia (antes vivía en LocationManager como filtro del
    // OS; ahora los puntos quietos SÍ llegan para la lógica de paradas, pero
    // no se persiste cada uno).
    private var lastSaved: Location? = null
    /** Fila del recorrido donde quedó [lastSaved]. */
    private var lastSavedId: Long? = null
    /** Fix del último registro para el servidor: si no hay otro, el siguiente repite posición. */
    private var lastRecordedFixNs = 0L
    /**
     * Inicio de la cuenta regresiva de 30 s (timer de generación, TGEN), con el
     * reloj monotónico: cambiar la hora del teléfono no puede cortar los
     * registros. Vuelve a empezar con cada registro y con cada evento.
     */
    @Volatile private var recordTimerStart = 0L
    /** Segundo del último registro ([RecordPolicy.uniqueEpoch]). */
    private var lastRecordEpoch = 0L
    /** El último registro repitió una posición vieja o salió sin ninguna. */
    private var lastRecordWithoutFix = false
    /** Desde dónde se mide el próximo tramo de la distancia recorrida. */
    private var distanceAnchor: Location? = null
    /** Recién iniciado: la primera posición se registra sin esperar los 30 s. */
    @Volatile private var firstRecordPending = false
    /**
     * Un registro a la vez: la posición nueva, la alarma y el control con el
     * teléfono despierto miran y corren [recordTimerStart] sin pisarse.
     */
    private val recordMutex = Mutex()

    companion object {
        const val ACTION_START = "com.rusertech.mobile.ACTION_START"
        const val ACTION_STOP = "com.rusertech.mobile.ACTION_STOP"
        private const val HEARTBEAT_REQUEST_CODE = 2
        private const val WAKELOCK_MS = 30_000L
        /** Espera mínima entre dos controles del timer de generación. */
        private const val TIMER_MIN_WAIT_MS = 50L
        // I5: radio del episodio de parada. 50 m > jitter típico de GPS
        // estacionado (incluso con precisión de 50 m aceptada por el filtro),
        // y un vehículo en marcha lo cruza en segundos aun a paso de hombre.
        private const val STOP_RADIUS_M = 50f
        // Auto-resume por distancia: alejarse más que esto del lugar donde se
        // declaró la parada, CON evidencia de vehículo en el fix actual, indica
        // que la parada terminó sin depender de la cadencia de fixes. Muy por
        // encima del jitter (≤ 50 m aceptados) y del tamaño de una playa de
        // carga típica. Alejarse caminando no cuenta (decisión de producto).
        private const val AUTO_RESUME_DISTANCE_M = 300f
        // Evidencia de vehículo, calibrada con recorridos reales a pie y en auto:
        //  - Velocidad: 4 m/s (≈ 14 km/h) en dos fixes distintos seguidos.
        //    Caminando aparecen picos aislados de velocidad de hasta ~3 m/s.
        //  - Desplazamiento: 200 m en la ventana de ~30 s (24 a 34 km/h de
        //    promedio) y más que la suma de precisiones. Caminando, los saltos
        //    de GPS llegan a ~150 m en 30 s.
        private const val VEHICLE_SPEED_MS = 4.0f
        private const val VEHICLE_WINDOW_DISPLACEMENT_M = 200f
        // Ventana aceptada para la hora del fix respecto del reloj del
        // teléfono. Fuera de ella la hora del fix se considera inválida
        // (receptor sin hora todavía, error de semana GPS, hora adelantada)
        // y se usa la del teléfono. Asimétrica: un fix puede ser viejo (lote,
        // callback demorado), pero no del futuro; un punto "futuro" quedaría
        // como la última posición conocida.
        private const val MAX_FIX_AGE_MS = 24 * 3_600_000L
        private const val MAX_FIX_AHEAD_MS = 5 * 60_000L

        /**
         * Instante de medición del fix (`location.time`, UTC). Si falta o
         * cae fuera de la ventana respecto de [now], se usa [now] para no
         * registrar un punto fuera del recorrido.
         */
        internal fun fixTimestamp(location: Location, now: Long): Long {
            val t = location.time
            val valid = t > 0 && t <= now + MAX_FIX_AHEAD_MS && now - t <= MAX_FIX_AGE_MS
            return if (valid) t else now
        }

        /**
         * Hora de un registro que se genera ahora con un fix de hace [ageMs]:
         * la hora GPS del fix más su antigüedad. Así un reloj del teléfono mal
         * puesto no corre las horas del recorrido, y `datetime − posAge` es el
         * instante en que se midió. Sin una hora GPS válida, la del teléfono.
         */
        internal fun recordTime(location: Location, ageMs: Long?, now: Long): Long {
            if (ageMs == null || location.time <= 0) return now
            // Se valida la hora ya sumada: validar la del fix haría que el mismo
            // fix pase de inválido a válido al envejecer y la hora salte.
            val time = location.time + ageMs
            val valid = time <= now + MAX_FIX_AHEAD_MS && now - time <= MAX_FIX_AGE_MS
            return if (valid) time else now
        }
        private const val NOTIFICATION_ID = 1001
        private const val REVOKED_NOTIFICATION_ID = 1002
        private const val CREDENTIAL_WARNING_NOTIFICATION_ID = 1003
        // Público: TrackingResume lo usa para el pedido discreto de reanudar.
        const val CHANNEL_ID = "rusertech_tracking_channel"
        /** Hora del último registro guardado en esta sesión, con o sin posición (métricas). */
        private val _lastRecordAt = MutableStateFlow<Long?>(null)
        val lastRecordAt: StateFlow<Long?> = _lastRecordAt.asStateFlow()
        /** Vencimiento del timer de generación (reloj monotónico); null = sin seguimiento. */
        private val _nextRecordAt = MutableStateFlow<Long?>(null)
        val nextRecordAt: StateFlow<Long?> = _nextRecordAt.asStateFlow()

        /** Un evento guardado es un registro: la cuenta de 30 s vuelve a empezar. */
        fun onEventRecorded() {
            if (_isRunning.value) instance?.restartRecordTimer()
        }

        /**
         * Detenido a propósito en este proceso. La intención se guarda en
         * segundo plano: hasta que se escriba, una alarma rezagada no puede
         * tomar la detención por un cierre del sistema.
         */
        @Volatile private var stoppedOnPurpose = false

        /** Servicio vivo en este proceso; null si no hay (se limpia en onDestroy). */
        @Volatile private var instance: TrackingService? = null

        /** true si no hay un seguimiento en marcha ni uno detenido a propósito. */
        fun canResume(): Boolean = !stoppedOnPurpose && instance?.isActiveOrStarting() != true

        /** Alarma del timer de generación: true si la tomó un seguimiento en marcha. */
        fun deliverHeartbeatAlarm(): Boolean {
            val service = instance ?: return false
            if (!_isRunning.value) return false
            service.onHeartbeatAlarm()
            return true
        }
        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()
        private val _lastLocation = MutableStateFlow<Location?>(null)
        // Último fix recibido, para la pantalla (mapa, velocidad, precisión).
        // Para la posición de un evento se usa freshLocation(): este valor se
        // conserva aunque el GPS deje de dar fixes.
        val lastLocation: StateFlow<Location?> = _lastLocation.asStateFlow()

        // A1: antigüedad máxima de un fix para presentarlo como posición
        // actual en un evento manual (SOS, cambio de estado, checkpoint). Más
        // viejo, el evento sale con la última posición guardada y la marca
        // staleLocation con su antigüedad (política de EventRepository).
        const val FRESH_FIX_MAX_AGE_MS = 120_000L

        /**
         * Último fix, si tiene a lo sumo [maxAgeMs] de antigüedad; null si es
         * más viejo o si no hay. La edad se mide con el reloj monotónico del
         * sistema (elapsedRealtimeNanos), no con el reloj del teléfono, que
         * se puede cambiar a mano.
         */
        fun freshLocation(maxAgeMs: Long = FRESH_FIX_MAX_AGE_MS): Location? {
            val location = _lastLocation.value ?: return null
            val fresh = isFixFresh(location.elapsedRealtimeNanos, SystemClock.elapsedRealtimeNanos(), maxAgeMs)
            return if (fresh) location else null
        }

        /** Antigüedad en segundos del último fix recibido; null si no hay o no se conoce. */
        fun lastFixAgeSeconds(): Long? = _lastLocation.value?.let { fixAgeMs(it) }?.div(1000)

        /**
         * true si el fix tomado en [fixElapsedNs] tiene a lo sumo [maxAgeMs]
         * de antigüedad en [nowElapsedNs] (ambos del reloj monotónico). Un
         * fix sin ese instante (0) o posterior a "ahora" no se considera
         * actual: ante la duda, el evento sale marcado como posición vieja.
         */
        internal fun isFixFresh(fixElapsedNs: Long, nowElapsedNs: Long, maxAgeMs: Long): Boolean {
            if (fixElapsedNs <= 0L) return false
            val ageNs = nowElapsedNs - fixElapsedNs
            return ageNs in 0L..(maxAgeMs * 1_000_000L)
        }

        /**
         * Antigüedad (ms) de [location], o null si no se puede calcular. Ver
         * la sobrecarga con los instantes explícitos.
         */
        fun fixAgeMs(location: Location): Long? = fixAgeMs(
            location.elapsedRealtimeNanos, SystemClock.elapsedRealtimeNanos(),
            location.time, System.currentTimeMillis()
        )

        /**
         * Antigüedad (ms) de un fix. Con su instante monotónico
         * ([fixElapsedNs] > 0) se mide con el reloj del sistema, que no se
         * puede cambiar a mano y no depende de la ventana de 24 h de
         * [fixTimestamp]; sin él, con la hora del teléfono. Devuelve null si
         * la antigüedad sale negativa o no hay ningún instante: quien la usa
         * marca la posición como vieja sin informar un número falso.
         */
        internal fun fixAgeMs(fixElapsedNs: Long, nowElapsedNs: Long, fixTimeMs: Long, nowMs: Long): Long? {
            val ageMs = when {
                fixElapsedNs > 0L -> (nowElapsedNs - fixElapsedNs) / 1_000_000L
                fixTimeMs > 0L -> nowMs - fixTimeMs
                else -> return null
            }
            return ageMs.takeIf { it >= 0L }
        }
        // Sección 10.1: true cuando el backend respondió 403 (acceso revocado a propósito)
        private val _accessRevoked = MutableStateFlow(false)
        val accessRevoked: StateFlow<Boolean> = _accessRevoked.asStateFlow()
        // Sección 10.1: true cuando el backend respondió 401 (API Key mal formada, NO detiene tracking)
        private val _credentialWarning = MutableStateFlow(false)
        val credentialWarning: StateFlow<Boolean> = _credentialWarning.asStateFlow()
        // B4: distancia acumulada de la sesión, en metros — suma de
        // distancias entre puntos consecutivos PERSISTIDOS (los mismos que
        // van a Room). Se reinicia al iniciar el tracking; el cálculo
        // definitivo por viaje vive en el backend, esto es informativo.
        private val _sessionDistanceM = MutableStateFlow(0f)
        val sessionDistanceM: StateFlow<Float> = _sessionDistanceM.asStateFlow()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> start()
            ACTION_STOP -> stop()
            // El sistema recreó el servicio después de matar el proceso.
            else -> resumeAfterKill(startId)
        }
        return START_STICKY
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    private fun isActiveOrStarting() = _isRunning.value || collectJob?.isActive == true

    /** Wakelock corto, siempre con tope: jamás uno permanente. */
    private fun shortWakeLock(tag: String): PowerManager.WakeLock =
        getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "rusertech:$tag")
            .apply { setReferenceCounted(false); acquire(WAKELOCK_MS) }

    private fun release(wl: PowerManager.WakeLock) { if (wl.isHeld) wl.release() }

    /**
     * El proceso murió con el seguimiento en curso (falta de memoria, cierre
     * del fabricante) y el sistema recreó el servicio. Se retoma; si Android
     * no lo permite en segundo plano, se le pide al conductor.
     */
    private fun resumeAfterKill(startId: Int) {
        if (isActiveOrStarting()) return
        if (stoppedOnPurpose) { stopSelf(startId); return }
        if (!serviceScope.isActive) serviceScope = newScope()
        val wl = shortWakeLock("resume")
        serviceScope.launch {
            val decision = TrackingResume.decide(this@TrackingService, userPreferences)
            val ask = withContext(Dispatchers.Main) {
                // Entre tanto pudo llegar un inicio o una detención.
                if (isActiveOrStarting()) return@withContext false
                if (decision == TrackingResume.Decision.NOTHING || stoppedOnPurpose) { stopSelf(startId); return@withContext false }
                if (decision == TrackingResume.Decision.START) try {
                    start()
                    android.util.Log.i("TrackingService", "Seguimiento retomado después de un cierre del sistema")
                    return@withContext false
                } catch (e: RuntimeException) {
                    // Android 12+: arranque en segundo plano no permitido
                    // (IllegalStateException); 14+: sin permiso (SecurityException).
                    android.util.Log.w("TrackingService", "El sistema no dejó retomar el seguimiento", e)
                }
                true
            }
            if (ask) {
                TrackingResume.askDriver(this@TrackingService, userPreferences)
                // Con el servicio detenido, la alarma pendiente todavía puede
                // retomarlo (HeartbeatReceiver).
                withContext(Dispatchers.Main) { stopSelf(startId) }
            }
        }.invokeOnCompletion { release(wl) }
    }

    private fun start() {
        stopping = false
        stoppedOnPurpose = false
        if (!serviceScope.isActive) serviceScope = newScope()
        _accessRevoked.value = false
        _credentialWarning.value = false
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification(getString(R.string.service_notification_text_active)))
        TrackingResume.clearRequest(this)
        // Hasta dejar programada la primera alarma: si el teléfono se duerme
        // antes, nada lo volvería a despertar.
        val startWakeLock = shortWakeLock("start")

        // Sección 10.1: escucha revocación (403) y advertencia de credenciales (401)
        // durante toda la vida del servicio — son dos reacciones distintas.
        authWatchJob?.cancel()
        authWatchJob = serviceScope.launch {
            launch { authEventBus.accessRevoked.collect { onAccessRevoked() } }
            launch { authEventBus.credentialWarning.collect { onCredentialWarning() } }
            // Custodia: notificación discreta (docs/PERFILES.md). Se vuelve a
            // publicar apenas se conoce el perfil o si cambia.
            launch {
                userPreferences.driverProfile.collect { profile ->
                    val custody = profile == "custody"
                    if (custody != discreetNotification) {
                        discreetNotification = custody
                        // En el hilo principal y solo con el servicio vivo: no
                        // revive una notificación después de detenerse.
                        withContext(Dispatchers.Main) {
                            if (!stopping && serviceScope.isActive) {
                                getSystemService(NotificationManager::class.java)
                                    .notify(NOTIFICATION_ID, buildNotification(getString(R.string.service_notification_text_active)))
                            }
                        }
                    }
                }
            }
        }

        collectJob?.cancel()
        collectJob = serviceScope.launch {
            try {
                val startIdentity = userPreferences.snapshot()
                identity = startIdentity
                if (startIdentity == null) { stopSelf(); return@launch }
                // 1.2.0: teléfono activado sin código de viaje canjeado: no hay
                // patente que reportar. Se apaga la intención para que el
                // arranque automático no lo reintente.
                if (!startIdentity.canTrack) {
                    userPreferences.setTracking(false)
                    stopSelf()
                    return@launch
                }
                // 1.2.0: la identidad se toma una vez, acá. Si la autorización
                // guardada deja de ser la de esta identidad (cierre del operador
                // visto al abrir la app, otro código), se detiene: seguir grabaría
                // el recorrido con la patente y la autorización anteriores (R1).
                // Se compara contra la identidad de arranque, no contra el primer
                // valor observado: un cambio entre ambas lecturas también cuenta.
                if (startIdentity.deviceActivated) {
                    authorizationWatchJob?.cancel()
                    authorizationWatchJob = serviceScope.launch {
                        userPreferences.authorization
                            .map { it?.id to it?.plate }
                            .distinctUntilChanged()
                            .collect { (id, plate) ->
                                if (id != startIdentity.authorizationId || plate != startIdentity.plate) {
                                    android.util.Log.w("TrackingService", "La autorización cambió con el servicio en marcha: se detiene")
                                    mainHandler.post { stop() }
                                }
                            }
                    }
                }
                // Antes de marcar el seguimiento en curso: compara con lo anterior.
                rebootWatch.onTrackingStarting()
                userPreferences.setTracking(true)
                _isRunning.value = true
                // Configuración operativa: del backend (último login) o defaults.
                config = userPreferences.operationalConfigSnapshot()
                // Estado limpio de detección por arranque (el objeto Service puede
                // reutilizarse entre start/stop).
                vehicleStoppedSince = 0L; stopEventSent = false; wasDeclared = false; movingSince = 0L
                stopAnchor = null; lastMovementPoint = null; lastSaved = null; lastSavedId = null; distanceAnchor = null
                lastRecordWithoutFix = false
                lastRecordedFixNs = 0L; firstRecordPending = true
                declaredStopAnchor = null; vehicleWindow.clear(); previousFixVehicleSpeed = false; previousFixElapsedNs = 0L
                startRecordTimer(SystemClock.elapsedRealtime())
                _sessionDistanceM.value = 0f  // B4: distancia por sesión
                locationManager.startUpdates(config)
                scheduleRecordAlarm()
                startRecordLoop()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Base sin espacio o permiso quitado justo ahora: sin seguimiento
                // y con aviso, en vez de cerrar la app en cada reintento.
                android.util.Log.e("TrackingService", "No se pudo iniciar el seguimiento", e)
                _isRunning.value = false
                TrackingResume.askDriver(this@TrackingService, userPreferences)
                mainHandler.post { locationManager.stopUpdates(); stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }
                return@launch
            } finally {
                release(startWakeLock)
            }

            locationManager.locations.collect { location ->
                // Un error al guardar (memoria llena) no puede cortar el
                // seguimiento: se registra y sigue con el próximo fix.
                try {
                    onLocation(location)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    android.util.Log.e("TrackingService", "No se pudo registrar la posición", e)
                }
            }
        }
        // Si se cancela antes de empezar, el finally no llega a correr.
        collectJob?.invokeOnCompletion { release(startWakeLock) }
        scheduleSyncWork()
    }

    /**
     * Un fix del GPS. En movimiento, cada uno queda en el recorrido del
     * teléfono (mapa, métricas); al servidor va un registro cada 30 s
     * ([recordIfDue]). Después se miran paradas y avisos.
     */
    private suspend fun onLocation(location: Location) {
        _lastLocation.value = location
        val id = identity ?: return
        val currentTrip = userPreferences.activeTrip.firstOrNull()

        // Corrección eventos 0,0: si algún evento quedó encolado sin
        // posición, este fix lo completa y lo despacha.
        try {
            eventRepository.onFixAvailable(id, location.latitude, location.longitude)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // El recorrido se guarda igual.
            android.util.Log.e("TrackingService", "No se pudieron completar los eventos sin posición", e)
        }

        val moved = lastSaved?.let { it.distanceTo(location) >= config.minDisplacementMeters } ?: true
        recordMutex.withLock {
            // Fused entrega dos veces el mismo fix al cambiar el
            // intervalo: no es una posición nueva.
            val repeated = lastSaved?.elapsedRealtimeNanos == location.elapsedRealtimeNanos
            val moving = moved || (location.hasSpeed() && location.speed >= LocationManager.SPEED_THRESHOLD_MS)
            if (!repeated && moving) {
                val point = trackPoint(location, currentTrip?.tripId)
                onPointSaved(location, locationRepository.saveTrackPoint(id, point))
                updateNotification(point.speedKmh()?.toInt())
            }
        }
        // El primer registro de la sesión, y el que sigue a un SOS sin la
        // posición actual, no esperan: el operador tiene que saber dónde está.
        val current = fixAgeMs(location)?.let { it <= OperationalConfig.RECORD_INTERVAL_MS } == true
        val power = getSystemService(PowerManager::class.java)
        // Sin alarmas exactas y con la pantalla apagada, la alarma puede
        // demorarse: el ritmo lo marcan los fixes, igual que en Doze.
        val dozing = power.isDeviceIdleMode || (!canBeExact() && !power.isInteractive)
        val recorded = recordIfDue(id, dozing = dozing) {
            firstRecordPending || (current && (eventRepository.sosNeedsPosition() || (dozing && lastRecordWithoutFix)))
        }
        if (recorded) scheduleRecordAlarm()
        val timerBefore = recordTimerStart
        checkAutoEvents(location, id, currentTrip?.tripId)
        // Un evento automático también corrió la cuenta: es otro registro.
        if (recorded || recordTimerStart != timerBefore) sendIfScreenOff(id)
    }

    /**
     * Sección 10.1 — 403: el operador desactivó el avl_user o revocó la API Key
     * a propósito. Detiene el tracking y deja una notificación explicando por qué,
     * en vez de simplemente morir en silencio (lo cual confundiría al conductor).
     */
    private fun onAccessRevoked() {
        _accessRevoked.value = true
        stop()
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(REVOKED_NOTIFICATION_ID, NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Acceso desactivado")
            .setContentText("Tu operador desactivó el seguimiento. Contactalo si es un error.")
            .setSmallIcon(R.drawable.ic_notification)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .build())
    }

    /**
     * Sección 10.1 — 401: la API Key está mal formada, típicamente un error de
     * carga durante el registro. NO se detiene el tracking — los puntos se
     * siguen guardando en Room con el mismo mecanismo offline-first de siempre.
     * Solo se avisa para que alguien corrija la credencial.
     */
    private fun onCredentialWarning() {
        _credentialWarning.value = true
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(CREDENTIAL_WARNING_NOTIFICATION_ID, NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Revisá tus credenciales")
            .setContentText("La API Key no es válida. El tracking sigue activo y guardando localmente.")
            .setSmallIcon(R.drawable.ic_notification)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build())
    }

    private suspend fun checkAutoEvents(location: Location, id: UserIdentity, tripId: String?) {
        val now = System.currentTimeMillis()
        val battery = BatteryUtil.getLevel(this)
        if (battery in 0..15 && now - lastBatteryAlert > 30 * 60_000L) {
            lastBatteryAlert = now
            eventRepository.createEvent(EventType.LOW_BATTERY, id, location.latitude, location.longitude,
                metadata = mapOf("battery_level" to battery.toString()), tripId = tripId)
        }

        // I5: la velocidad solo cuenta con hasSpeed() — sin esa verificación,
        // un fix sin velocidad lee 0.0 y más de la mitad de los fixes de un
        // turno real llegan así. Cuatro señales de movimiento:
        //  1. velocidad VÁLIDA sobre umbral (inicia y sostiene episodio);
        //  2. salir del radio del ancla de parada (inicia episodio — el
        //     jitter estacionado oscila alrededor del ancla sin salir);
        //  3. desplazamiento contra el último punto del episodio EN CURSO
        //     (solo SOSTIENE: lastMovementPoint es null sin episodio, así
        //     que el jitter estacionado no puede iniciar movimiento ni
        //     bloquear el MOB_STOP). Sin esta tercera señal, el ancla se
        //     limpia al primer fix en movimiento y los fixes sin velocidad
        //     posteriores cortan el episodio: el contador continuo del
        //     auto-resume se reinicia y los minutos no se completan nunca.
        val fastEnough = location.hasSpeed() && location.speed >= LocationManager.SPEED_THRESHOLD_MS
        val leftStopRadius = stopAnchor?.let { it.distanceTo(location) > STOP_RADIUS_M } ?: false
        val sustainedMovement = lastMovementPoint?.let {
            it.distanceTo(location) >= config.minDisplacementMeters
        } ?: false
        //  4. desplazamiento de VEHÍCULO en ~30 s (VEHICLE_WINDOW_DISPLACEMENT_M):
        //     cubre los fixes sin velocidad a velocidad de marcha. Ni la
        //     caminata ni los saltos de GPS caminando lo alcanzan.
        val vehicleWindowMoving = vehicleWindow.addAndCheck(location)
        // Evidencia de VEHÍCULO en este fix: la exige el auto-resume por
        // distancia. Velocidad válida ≥ VEHICLE_SPEED_MS en DOS fixes seguidos
        // (un pico aislado de GPS caminando no alcanza), o la ventana de
        // vehículo. Las señales 1 a 3 no sirven acá: caminando aparecen picos
        // de velocidad sobre SPEED_THRESHOLD_MS y se sale del radio del ancla.
        // Fused puede re-entregar el último fix al re-registrar el pedido de
        // ubicación (cambio de intervalo): un fix repetido no es un segundo fix.
        val vehicleSpeedNow = location.hasSpeed() && location.speed >= VEHICLE_SPEED_MS
        val isNewFix = location.elapsedRealtimeNanos != previousFixElapsedNs
        val vehicleEvidence = (isNewFix && vehicleSpeedNow && previousFixVehicleSpeed) || vehicleWindowMoving
        if (isNewFix) {
            previousFixVehicleSpeed = vehicleSpeedNow
            previousFixElapsedNs = location.elapsedRealtimeNanos
        }
        val isMoving = fastEnough || leftStopRadius || sustainedMovement || vehicleWindowMoving
        // La referencia sobrevive a la limpieza del ancla y muere con el episodio.
        lastMovementPoint = if (isMoving) location else null
        val driverState = DriverState.fromValue(userPreferences.driverStateSnapshot())

        // Auto-resume por distancia: el ancla es el primer fix DETENIDO con la
        // parada declarada vigente. Declarar en marcha (antes de llegar al
        // lugar) no arma el auto-resume por distancia hasta que el vehículo
        // se detiene; quien declara y nunca frena sale por el criterio de
        // tiempo. Alejarse más de AUTO_RESUME_DISTANCE_M con evidencia de
        // vehículo termina la parada aunque el movimiento no sea continuo
        // (tránsito detenido a ratos). Alejarse caminando no la termina: el
        // vehículo sigue parado.
        if (driverState?.isDeclaredStop == true) {
            val anchor = declaredStopAnchor
                ?: if (!isMoving) location.also { declaredStopAnchor = it } else null
            if (anchor != null && vehicleEvidence && anchor.distanceTo(location) > AUTO_RESUME_DISTANCE_M) {
                autoResume(id, location, tripId, criterion = "distancia")
                return
            }
        } else {
            declaredStopAnchor = null
        }

        // H3: con un episodio de parada abierto, moverse SIN evidencia de
        // vehículo es el conductor caminando (entrega, baño, oficina): el
        // vehículo sigue parado. Ese movimiento no cierra el episodio ni
        // reinicia el reloj del MOB_STOP, y tampoco suma al auto-resume por
        // tiempo. El episodio termina con evidencia de vehículo o al alejarse
        // más de AUTO_RESUME_DISTANCE_M del ancla (tránsito muy lento, que
        // por GPS no se distingue de una caminata).
        val driverDistanceM = stopAnchor?.distanceTo(location) ?: 0f
        val walkingAway = isMoving && vehicleStoppedSince != 0L && !vehicleEvidence &&
            driverDistanceM <= AUTO_RESUME_DISTANCE_M

        if (!isMoving || walkingAway) {
            movingSince = 0L
            if (vehicleStoppedSince == 0L) {
                vehicleStoppedSince = now
                stopAnchor = location  // acá empieza el episodio de parada
            }

            // FIX-10 supresión inteligente: con una parada DECLARADA
            // (stopped_*) no hay anomalía — el MOB_STOP automático se calla.
            // MOB_STOP queda reservado para la parada NO declarada más larga
            // que el umbral configurado: esa es la señal de seguridad.
            //
            // Regla: MOB_STOP = "stopThresholdMinutes detenido SIN declarar".
            // Mientras la parada está declarada el reloj no avanza (se
            // reinicia en cada fix). Al reanudar sin moverse, el reloj vuelve
            // a cero en el PRIMER fix sin declaración, así el MOB_STOP sale
            // recién stopThresholdMinutes después de ese fix, hayan llegado
            // fixes durante la parada o no. Escenario: parada declarada en un
            // galpón techado o una playa de carga sin GPS; sin este reinicio,
            // el primer fix tras reanudar encontraba el reloj en el último fix
            // anterior a la parada y disparaba un MOB_STOP inmediato y falso.
            // El ancla de parada no se toca: sigue marcando dónde empezó el
            // episodio.
            val declared = driverState?.isDeclaredStop == true
            if (declared) {
                wasDeclared = true
                vehicleStoppedSince = now
            } else if (wasDeclared) {
                wasDeclared = false
                vehicleStoppedSince = now
            } else if (!stopEventSent && now - vehicleStoppedSince > config.stopThresholdMs) {
                // La posición del evento es la del TELÉFONO (el evento también
                // entra al recorrido: regla 13, nada de puntos donde el
                // teléfono no estuvo). Con el teléfono fuera del radio de
                // parada, Meta agrega dónde quedó detenido el vehículo (el
                // ancla) y a qué distancia está el teléfono.
                val meta = buildMap {
                    put("stop_duration_seconds", ((now - vehicleStoppedSince) / 1000).toString())
                    val anchor = stopAnchor
                    if (anchor != null && driverDistanceM > STOP_RADIUS_M) {
                        put("phone_distance_m", driverDistanceM.toInt().toString())
                        put("vehicle_lat", anchor.latitude.toString())
                        put("vehicle_lon", anchor.longitude.toString())
                    }
                }
                eventRepository.createEvent(EventType.VEHICLE_STOP, id, location.latitude, location.longitude,
                    metadata = meta, tripId = tripId)
                stopEventSent = true  // un solo MOB_STOP por episodio de parada
            }
        } else {
            vehicleStoppedSince = 0L
            stopEventSent = false
            stopAnchor = null  // terminó el episodio de parada

            // FIX-10 auto-resume: con parada declarada pero el vehículo
            // moviéndose a velocidad de marcha durante autoResumeMinutes
            // CONTINUOS, el conductor olvidó reanudar → MOB_RESUME automático
            // y vuelta a en_route. Evita estados zombis.
            if (driverState?.isDeclaredStop == true) {
                if (movingSince == 0L) movingSince = now
                if (now - movingSince >= config.autoResumeMs) {
                    autoResume(id, location, tripId, criterion = "tiempo")
                }
            } else {
                movingSince = 0L
            }
        }
    }

    /**
     * MOB_RESUME automático: el conductor declaró una parada y se fue sin
     * reanudar. Vuelve a en_route. [criterion] queda en Meta para que el
     * operador sepa qué lo disparó: "tiempo" (movimiento continuo durante
     * autoResumeMinutes) o "distancia" (más de AUTO_RESUME_DISTANCE_M del
     * lugar donde se declaró la parada, con evidencia de vehículo en el fix).
     */
    private suspend fun autoResume(id: UserIdentity, location: Location, tripId: String?, criterion: String) {
        userPreferences.setDriverState(DriverState.EN_ROUTE.value)
        eventRepository.createEvent(EventType.RESUME, id, location.latitude, location.longitude,
            metadata = mapOf("auto" to "true", "criterio" to criterion), tripId = tripId)
        movingSince = 0L
        declaredStopAnchor = null
    }

    /** Punto del recorrido a partir de un fix. */
    private fun trackPoint(location: Location, tripId: String?, ageSeconds: Long? = null) = LocationPoint(
        latitude = location.latitude, longitude = location.longitude,
        accuracy = location.accuracy,
        speed = if (location.hasSpeed()) location.speed else LocationPoint.SPEED_UNKNOWN,
        heading = if (location.hasBearing()) location.bearing else 0f,
        altitude = location.altitude,
        battery = BatteryUtil.getLevel(this),
        // Hora del fix (GPS), no la del procesamiento: el recorrido es
        // evidencia y cada punto lleva el instante en que se midió.
        timestamp = fixTimestamp(location, System.currentTimeMillis()),
        tripId = tripId,
        fixAgeSeconds = ageSeconds
    )

    /** B4: acumula la distancia entre puntos guardados consecutivos. */
    private fun onPointSaved(location: Location, rowId: Long) {
        // Un avance menor al mínimo no se suma todavía, pero tampoco se pierde.
        val distance = distanceAnchor?.distanceTo(location)
        if (distance == null || distance >= config.minDisplacementMeters) {
            _sessionDistanceM.value += distance ?: 0f
            distanceAnchor = location
        }
        lastSaved = location
        lastSavedId = rowId
    }

    // ------------------------------------------------------------------
    // Timer de generación (TGEN)
    // ------------------------------------------------------------------

    /** La cuenta de 30 s corre desde [startMs] (reloj monotónico). */
    private fun startRecordTimer(startMs: Long) {
        recordTimerStart = startMs
        _nextRecordAt.value = startMs + OperationalConfig.RECORD_INTERVAL_MS
    }

    /** Un evento reinicia la cuenta: el próximo registro sale 30 s después de él. */
    private fun restartRecordTimer() {
        startRecordTimer(SystemClock.elapsedRealtime())
        _lastRecordAt.value = System.currentTimeMillis()
        scheduleRecordAlarm()
    }

    /**
     * Cuenta regresiva con el teléfono despierto. La alarma cubre el resto: con
     * el procesador dormido este ciclo no corre ni gasta.
     */
    private fun startRecordLoop() {
        recordJob?.cancel()
        recordJob = serviceScope.launch {
            while (true) {
                val wait = recordTimerStart + OperationalConfig.RECORD_INTERVAL_MS - SystemClock.elapsedRealtime()
                delay(wait.coerceAtLeast(TIMER_MIN_WAIT_MS))
                try {
                    identity?.let {
                        if (recordIfDue(it)) { scheduleRecordAlarm(); sendIfScreenOff(it) }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    android.util.Log.e("TrackingService", "No se pudo guardar el registro", e)
                    delay(OperationalConfig.RECORD_INTERVAL_MS)
                }
            }
        }
    }

    /**
     * Con la pantalla apagada el teléfono puede dormirse antes de que venza el
     * timer de despacho: el envío sale ya, con el procesador retenido lo justo
     * (`sendNow` tiene su propio tope). Aparte, para no frenar los fixes.
     */
    private fun sendIfScreenOff(id: UserIdentity) {
        if (getSystemService(PowerManager::class.java).isInteractive) return
        val wl = shortWakeLock("send")
        serviceScope.launch { locationRepository.sendNow(id) }.invokeOnCompletion { release(wl) }
    }

    /**
     * Genera un registro si el timer llegó a 0, y lo reinicia. Lo llaman el
     * ciclo, la alarma y cada fix: el primero que llega lo hace y los demás lo
     * encuentran hecho. [urgent]: no espera al timer; se evalúa con el turno ya
     * tomado, porque otro pudo registrar esta misma posición. true si lo generó.
     */
    private suspend fun recordIfDue(
        id: UserIdentity, dozing: Boolean = false, urgent: suspend () -> Boolean = { false }
    ): Boolean =
        recordMutex.withLock {
            val force = urgent()
            val start = recordTimerStart
            val elapsed = SystemClock.elapsedRealtime() - start
            if (!force && !RecordPolicy.isDue(elapsed, locationManager.intervalMs, dozing)) return@withLock false
            record(id, now = force)
            // Un evento guardado mientras tanto pudo reiniciar la cuenta: manda el más nuevo.
            val next = RecordPolicy.nextStart(start, SystemClock.elapsedRealtime())
            if (next > recordTimerStart) startRecordTimer(next)
            true
        }

    /**
     * Registro de posición para el servidor: con el timer activo sale uno cada
     * [OperationalConfig.RECORD_INTERVAL_MS] (30 s), haya o no GPS. Lleva la
     * última posición y su antigüedad (`posAge`). Si no hubo un fix nuevo desde
     * el registro anterior, va sin velocidad ni rumbo; sin ninguna posición
     * conocida, sale sin ubicación.
     *
     * POR QUÉ AlarmManager además de delay(): delay() no despierta el CPU. Con
     * el teléfono quieto y la pantalla apagada, Doze suspende el procesador y
     * el timer queda congelado hasta que el dispositivo despierte por otra
     * razón (conductor esperando en un depósito). El Foreground Service
     * mantiene vivo el PROCESO, no impide la suspensión del CPU.
     * setExactAndAllowWhileIdle despierta el teléfono aun en Doze.
     *
     * Límites conocidos, NO son bugs:
     *  - En Doze el sistema limita las alarmas: hasta Android 11, ~1 cada 9
     *    minutos; desde Android 12, por cuota horaria (ver
     *    [RecordPolicy.alarmIntervalMs]). Los 30 s se estiran a ese ritmo:
     *    aceptado por Gustavo el 26/12/2026. Con la batería "Sin
     *    restricciones" no hay cuota.
     *  - Sin el permiso SCHEDULE_EXACT_ALARM (en Android 14+ viene denegado),
     *    se cae a setAndAllowWhileIdle: inexacta, también ejecuta en Doze.
     *
     * NO usar un wakelock permanente como alternativa: resolvería el timer a
     * costa de la batería, y el consumo por hora medido en campo es una de
     * las mejores cualidades del producto.
     */
    private suspend fun record(id: UserIdentity, now: Boolean) {
        val nowMs = System.currentTimeMillis()
        val tripId = userPreferences.activeTrip.firstOrNull()?.tripId
        val source = _lastLocation.value ?: lastSaved
        if (source != null) {
            // Antigüedad con el reloj monotónico: no depende de la hora del
            // teléfono. null (no calculable) sale como posición vieja.
            val ageMs = fixAgeMs(source)
            val isNew = source.elapsedRealtimeNanos != lastRecordedFixNs &&
                ageMs != null && ageMs <= OperationalConfig.RECORD_INTERVAL_MS
            val epoch = recordTime(source, ageMs, nowMs) / 1000
            val uniqueEpoch = RecordPolicy.uniqueEpoch(epoch, lastRecordEpoch)
            val recordTime = uniqueEpoch * 1000
            // Un segundo más tarde, un segundo más vieja: la medición es la misma.
            val base = trackPoint(source, tripId, ageMs?.div(1000)?.plus(uniqueEpoch - epoch))
            lastRecordEpoch = uniqueEpoch
            if (isNew) {
                val trackId = lastSavedId.takeIf { lastSaved?.elapsedRealtimeNanos == source.elapsedRealtimeNanos }
                val rowId = locationRepository.saveLocation(id, base, recordTime, trackId, now)
                if (trackId == null) {
                    onPointSaved(source, rowId)
                    updateNotification(base.speedKmh()?.toInt())
                }
                eventRepository.onPositionRecorded()
            } else {
                // Sin fix nuevo no hay velocidad ni rumbo medibles.
                locationRepository.saveLocation(
                    id, base.copy(speed = 0f, heading = 0f, timestamp = recordTime, isHeartbeat = true), recordTime, now = now
                )
            }
            lastRecordedFixNs = source.elapsedRealtimeNanos
            lastRecordWithoutFix = !isNew
        } else {
            lastRecordWithoutFix = true
            lastRecordEpoch = nowMs / 1000
            // El servicio recién arranca sin fix: la última posición de Room.
            val lastKnown = locationRepository.lastKnownPoint()
            if (lastKnown == null) {
                locationRepository.savePresenceWithoutPosition(nowMs)
            } else {
                locationRepository.saveLocation(id, LocationPoint(
                    latitude = lastKnown.latitude, longitude = lastKnown.longitude,
                    accuracy = lastKnown.accuracy, speed = 0f, heading = 0f,
                    altitude = lastKnown.altitude,
                    battery = BatteryUtil.getLevel(this),
                    timestamp = nowMs,
                    tripId = tripId,
                    isHeartbeat = true,
                    // Desde el fix GPS: la fila puede ser otra repetida. Sin
                    // dato (antigüedad desconocida, o reloj del teléfono detrás
                    // de la hora GPS) queda null: nunca 0.
                    fixAgeSeconds = lastKnown.fixTimeMs()?.let { nowMs - it }?.takeIf { it >= 0 }?.div(1000)
                ))
            }
        }
        // Con una posición de esta sesión ya registrada, manda el timer.
        if (source != null) firstRecordPending = false
        _lastRecordAt.value = nowMs
    }

    private fun recordAlarmIntent(): PendingIntent =
        PendingIntent.getBroadcast(
            this, HEARTBEAT_REQUEST_CODE,
            // Prioridad de primer plano: la cola común la comparten todas las
            // apps y puede demorar la entrega.
            Intent(this, HeartbeatReceiver::class.java).addFlags(Intent.FLAG_RECEIVER_FOREGROUND),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    /**
     * (Re)programa la alarma para el próximo vencimiento del timer de
     * generación. Mismo PendingIntent (mismo requestCode): cada set() PISA la
     * alarma anterior. Se llama después de cada registro y de cada evento.
     */
    private fun scheduleRecordAlarm() {
        if (stopping) return
        val am = getSystemService(AlarmManager::class.java)
        val atLeastS = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        val canBeExact = canBeExact()
        val power = getSystemService(PowerManager::class.java)
        val quotaApplies = atLeastS && power.isDeviceIdleMode && !power.isIgnoringBatteryOptimizations(packageName)
        val interval = RecordPolicy.alarmIntervalMs(quotaApplies, canBeExact)
        val now = SystemClock.elapsedRealtime()
        // Ya vencida (falló el guardado): un intervalo completo desde ahora,
        // para no despertar el teléfono en un bucle.
        val at = (recordTimerStart + interval).takeIf { it > now } ?: (now + interval)
        val pi = recordAlarmIntent()
        if (canBeExact) am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi)
        else am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, pi)
    }

    private fun canBeExact(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
        getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    private fun cancelRecordAlarm() {
        getSystemService(AlarmManager::class.java).cancel(recordAlarmIntent())
    }

    /**
     * La alarma venció. Wakelock corto con timeout: la alarma despierta el
     * CPU solo para entregar el intent, y sin sostenerlo unos segundos el
     * Room insert / intento de envío podrían quedar suspendidos a mitad de
     * camino. 30 s de tope — jamás un wakelock permanente.
     */
    private fun onHeartbeatAlarm() {
        val id = identity ?: return
        val wl = shortWakeLock("heartbeat")
        serviceScope.launch {
            try {
                recordIfDue(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.e("TrackingService", "Falló el registro", e)
            } finally {
                // Siempre queda una próxima alarma, aunque falle el guardado.
                scheduleRecordAlarm()
            }
            // Con la pantalla encendida alcanza el timer de despacho. Si no, el
            // teléfono puede dormirse al soltar el procesador: el envío tiene
            // que terminar antes. También si el registro ya estaba guardado.
            if (getSystemService(PowerManager::class.java).isInteractive) locationRepository.requestSend()
            else locationRepository.sendNow(id)
        }.invokeOnCompletion {
            // Acá y no en un finally: si el scope se cancela antes de que
            // arranque la corrutina, el finally no llega a correr.
            release(wl)
        }
    }

    private fun stop() {
        // Una sola vez por sesión: el vigilante de autorización y ACTION_STOP
        // pueden llegar casi juntos.
        if (stopping) return
        stopping = true
        stoppedOnPurpose = true
        locationManager.stopUpdates()
        _isRunning.value = false; _lastLocation.value = null; _nextRecordAt.value = null
        // I1 SIN runBlocking. La garantía de I1 es que esta escritura NO
        // muere con serviceScope.cancel() — y la da el scope de APLICACIÓN:
        // no es hijo del serviceScope, la cancelación de abajo no lo toca, y
        // el proceso sigue vivo tras stopSelf().
        //
        // ⚠️ NO volver esto a runBlocking: stop() corre en el hilo principal
        // del servicio, y bloquearlo hasta el fsync de DataStore produce ANR
        // en dispositivos con almacenamiento lento (reproducido en campo).
        // Si hace falta garantía de ejecución, la respuesta es un scope que
        // sobreviva — nunca bloquear el main.
        appScope.launch {
            userPreferences.setTracking(false)
            // Detener CIERRA la sesión de rastro: lo anterior a este instante
            // deja de dibujarse en el mapa. Solo presentación local — los
            // puntos ya enviados quedan en telemetry como histórico. Los
            // reinicios del servicio (reboot, kill del OEM) no pasan por acá:
            // el rastro de un turno sobrevive a esas muertes.
            userPreferences.setTrailClearedAt(System.currentTimeMillis())
        }
        cancelRecordAlarm()
        // Lo último guardado sale sin esperar al timer de despacho: sin el
        // servicio en primer plano, el sistema puede cerrar la app enseguida.
        locationRepository.requestSend(now = true)
        collectJob?.cancel(); authWatchJob?.cancel(); authorizationWatchJob?.cancel(); recordJob?.cancel()
        serviceScope.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        locationManager.stopUpdates()
        if (serviceScope.isActive) serviceScope.cancel()
        // La alarma del timer NO se cancela acá a propósito: onDestroy
        // también corre cuando el sistema mata el servicio con el tracking
        // vigente, y en ese caso la alarma pendiente lo retoma
        // (HeartbeatReceiver).
        // stop() —la detención deliberada— sí la cancela.
        _isRunning.value = false; _lastLocation.value = null; _nextRecordAt.value = null
        super.onDestroy()
    }

    private fun newScope() = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }

    private fun scheduleSyncWork() {
        val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        val request = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, WorkRequest.MIN_BACKOFF_MILLIS, TimeUnit.MILLISECONDS)
            .build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork("rusertech_sync", ExistingPeriodicWorkPolicy.KEEP, request)

        // Sección 29: fotos de carga pendientes, en un worker separado.
        val attachmentRequest = PeriodicWorkRequestBuilder<AttachmentSyncWorker>(15, TimeUnit.MINUTES)
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, WorkRequest.MIN_BACKOFF_MILLIS, TimeUnit.MILLISECONDS)
            .build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "rusertech_attachment_sync", ExistingPeriodicWorkPolicy.KEEP, attachmentRequest
        )
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(CHANNEL_ID, getString(R.string.service_channel_name), NotificationManager.IMPORTANCE_LOW)
            .apply { description = getString(R.string.service_channel_description); setShowBadge(false); enableLights(false); enableVibration(false) }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    /**
     * Perfil de custodia: título y texto neutros, sin velocidad. Arranca en
     * true: hasta conocer el perfil se muestra la neutra (un reinicio no
     * muestra la marca a un custodio); camión pasa a la normal al leerlo.
     */
    @Volatile private var discreetNotification = true

    private fun buildNotification(content: String): Notification {
        val discreet = discreetNotification
        val openPending = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java).apply { flags = Intent.FLAG_ACTIVITY_SINGLE_TOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stopPending = PendingIntent.getService(this, 1,
            Intent(this, TrackingService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(if (discreet) R.string.service_notification_title_discreet else R.string.service_notification_title))
            .setContentText(if (discreet) getString(R.string.service_notification_text_discreet) else content)
            .setSmallIcon(R.drawable.ic_notification).setOngoing(true).setSilent(true)
            .setContentIntent(openPending)
            .addAction(R.drawable.ic_notification, getString(R.string.service_notification_action_stop), stopPending)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE).build()
    }

    private fun updateNotification(speedKmh: Int?) {
        // Discreta: el texto no cambia, no se vuelve a publicar en cada punto.
        if (discreetNotification) return
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, buildNotification(
            getString(R.string.service_notification_text_active) + speedKmh?.let { " · $it km/h" }.orEmpty()
        ))
    }
}
