package com.rusertech.mobile.ui.tracking

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material3.*
import androidx.compose.runtime.*
// rememberSaveable vive en el subpaquete .saveable: el comodín
// androidx.compose.runtime.* NO lo cubre y sin este import no compila.
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import com.rusertech.mobile.BuildConfig
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.rusertech.mobile.R
import com.rusertech.mobile.domain.model.DriverState
import com.rusertech.mobile.ui.common.BackgroundNoticeBanner
import com.rusertech.mobile.util.BackgroundNotice
import com.rusertech.mobile.util.FixStaleness
import com.rusertech.mobile.ui.common.SosHoldButton
import com.rusertech.mobile.ui.common.sosButtonText
import com.rusertech.mobile.ui.common.sosHintIsWarning
import com.rusertech.mobile.ui.theme.*
import com.rusertech.mobile.util.BatteryUtil

/** P-26: cada cuánto se vuelve a pedir el fix único para un SOS en cola (app en pantalla). */
private const val SOS_FIX_RETRY_MS = 150_000L

// P-34: cada cuánto se revisa, con la pantalla visible, si un evento sin
// enviar ya cuenta como trabado.
private const val UNSENT_CLOCK_TICK_MS = 30_000L

/** Refresco de TGEN y TDESP: varias veces por segundo, para no saltear números. */
private const val TIMERS_TICK_MS = 250L

// P-34: antigüedad mínima de un evento sin enviar, sin red, para avisar.
private const val UNSENT_OFFLINE_MIN_MS = 60_000L

/** P-26: tope de la pantalla encendida mientras un SOS espera el GPS. */
private const val SOS_KEEP_SCREEN_ON_MAX_MS = 15 * 60_000L

/** P-26: batería mínima (%) para mantener la pantalla encendida sin cargador. */
private const val SOS_KEEP_SCREEN_ON_MIN_BATTERY = 20

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackingScreen(
    onLogout: () -> Unit,
    onTripFinished: () -> Unit,  // I2: completar viaje NO es desloguear
    onNavigateToEvents: () -> Unit,
    onNavigateToAttachments: () -> Unit,  // Sección 29
    onNavigateToMap: () -> Unit,
    onNavigateToMetrics: () -> Unit,
    viewModel: TrackingViewModel = hiltViewModel()
) {
    val identity by viewModel.userIdentity.collectAsStateWithLifecycle()
    // 1.2.0: teléfono activado (viajes del servidor) o identidad 1.1.x.
    // Sin identidad (credencial dada de baja) también: nada que purgar.
    val deviceMode = identity == null || identity?.deviceActivated == true
    val freeAuthorization by viewModel.freeAuthorization.collectAsStateWithLifecycle()
    // 1.2.0: sin viaje abierto no hay seguimiento posible: a la bandeja de viajes.
    val authorizationGone = identity?.deviceActivated == true && identity?.authorizationId == null
    LaunchedEffect(authorizationGone) { if (authorizationGone) onTripFinished() }
    val isTracking by viewModel.isTracking.collectAsStateWithLifecycle()
    val sosResult by viewModel.sosResult.collectAsStateWithLifecycle()
    val locationEnabled by viewModel.locationEnabled.collectAsStateWithLifecycle()
    val trackingIntended by viewModel.trackingIntended.collectAsStateWithLifecycle()
    val lastLocation by viewModel.lastLocation.collectAsStateWithLifecycle()
    val currentAddress by viewModel.currentAddress.collectAsStateWithLifecycle()
    val isOnline by viewModel.isOnline.collectAsStateWithLifecycle()
    val pendingCount by viewModel.pendingCount.collectAsStateWithLifecycle()
    val accessRevoked by viewModel.accessRevoked.collectAsStateWithLifecycle()
    val credentialWarning by viewModel.credentialWarning.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val battery = remember { BatteryUtil.getLevel(context) }

    val activeTrip by viewModel.activeTrip.collectAsStateWithLifecycle()
    val driverName by viewModel.driverName.collectAsStateWithLifecycle()
    val driverPhotoAt by viewModel.driverPhotoAt.collectAsStateWithLifecycle()
    val isCustody by viewModel.isCustody.collectAsStateWithLifecycle()
    var showEndTripDialog by remember { mutableStateOf(false) }
    // B7: cerrar sesión con confirmación de texto (el ícono solo no se lee
    // como "salir") — y llamando de verdad a viewModel.logout(): el ícono
    // anterior SOLO navegaba, la purga de FIX-7 nunca corría desde la UI.
    var showLogoutDialog by remember { mutableStateOf(false) }
    var showReactivateDialog by remember { mutableStateOf(false) }
    // 1.2.0: con el acceso desactivado, la única salida es pedir la activación de nuevo.
    val canReactivate = accessRevoked && deviceMode
    if (showReactivateDialog) {
        AlertDialog(
            onDismissRequest = { showReactivateDialog = false },
            title = { Text("Volver a activar", color = TextPrimary) },
            text = {
                Text(
                    "El operador desactivó este teléfono. Vas a pedir la activación de nuevo. " +
                        "Lo que falta enviar queda guardado y se envía cuando lo aprueben.",
                    color = TextSecondary
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showReactivateDialog = false
                    viewModel.reactivate(onLogout)
                }) { Text("Volver a activar", color = SOSRed) }
            },
            dismissButton = {
                TextButton(onClick = { showReactivateDialog = false }) { Text("Cancelar", color = TextPrimary) }
            },
            containerColor = DeepSpaceTop
        )
    }
    // B6: al declarar parada sanitaria se pide el lugar (metadata).
    var showSanitaryOptions by remember { mutableStateOf(false) }
    // Destino intermedio: referencia opcional en texto libre (metadata).
    var showWaypointDialog by remember { mutableStateOf(false) }
    // Detener el Tracking Libre cierra la sesión de rastro: se avisa antes.
    var showEndFreeDialog by remember { mutableStateOf(false) }
    // B4: distancia acumulada de la sesión.
    val sessionDistanceM by viewModel.sessionDistanceM.collectAsStateWithLifecycle()

    // FIX-10: estado operativo del conductor + bottom sheet para declararlo.
    val driverState by viewModel.driverState.collectAsStateWithLifecycle()
    var showStateSheet by remember { mutableStateOf(false) }

    // ------------------------------------------------------------------
    // C1: permiso de ubicación en segundo plano.
    // Sin "Permitir todo el tiempo", el tracking NO se reanuda tras reboot
    // (el FGS arrancado desde background no recibe fixes en Android 11+).
    // No es bloqueante para el uso en primer plano, pero la advertencia
    // queda siempre visible y el diálogo manda a Settings (en Android 11+
    // el permiso no se concede por diálogo directo).
    // ------------------------------------------------------------------
    var hasBgPermission by remember {
        mutableStateOf(com.rusertech.mobile.ui.common.PermissionHandler.hasBackgroundLocation(context))
    }
    // A1: con Compose UI 1.7, LocalLifecycleOwner ya no vive en
    // androidx.compose.ui.platform — se movió a androidx.lifecycle.compose
    // (lifecycle 2.8+, que este proyecto ya usa). Referenciar el viejo
    // rompería la compilación con el BOM nuevo.
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        // Re-chequear al volver de Settings (ON_RESUME).
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                hasBgPermission = com.rusertech.mobile.ui.common.PermissionHandler.hasBackgroundLocation(context)
                // SOS en cola sin posición con el seguimiento detenido: se
                // vuelve a pedir el fix cada vez que la app vuelve a pantalla.
                viewModel.retryQueuedSos()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    // Ídem cuando el conductor activa la ubicación del teléfono (el banner
    // de ubicación apagada lo lleva a Ajustes).
    LaunchedEffect(locationEnabled) {
        if (locationEnabled) viewModel.retryQueuedSos()
    }
    // P-26: un SOS sin ubicación con el seguimiento detenido solo la consigue
    // con el fix único, que necesita la app en pantalla. Mientras tanto la
    // pantalla no se apaga sola, con condiciones para no agotar la batería
    // que mantiene vivo el aviso:
    // - solo esta pantalla y con la ubicación del teléfono activada y el
    //   permiso de ubicación precisa (sin ellos el fix no puede llegar);
    // - con más de SOS_KEEP_SCREEN_ON_MIN_BATTERY % de batería o cargando;
    // - como máximo SOS_KEEP_SCREEN_ON_MAX_MS. Pasado el tope la pantalla se
    //   apaga como siempre y el reintento sigue al volver a la app.
    // Custodia: no se hace, el teléfono encendido delataría el SOS.
    val sosWithoutPosition by viewModel.sosWithoutPosition.collectAsStateWithLifecycle()
    val rootView = androidx.compose.ui.platform.LocalView.current
    val wantScreenOn = sosWithoutPosition != null && !isCustody && !isTracking && locationEnabled
    var screenOnAllowed by remember { mutableStateOf(false) }
    LaunchedEffect(wantScreenOn) {
        screenOnAllowed = false
        if (!wantScreenOn) return@LaunchedEffect
        val fine = androidx.core.content.ContextCompat.checkSelfPermission(
            context, android.Manifest.permission.ACCESS_FINE_LOCATION
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val charging = runCatching {
            context.getSystemService(android.os.BatteryManager::class.java).isCharging
        }.getOrDefault(false)
        val level = BatteryUtil.getLevel(context)
        val batteryOk = charging || level < 0 || level > SOS_KEEP_SCREEN_ON_MIN_BATTERY
        if (!fine || !batteryOk) return@LaunchedEffect
        screenOnAllowed = true
        kotlinx.coroutines.delay(SOS_KEEP_SCREEN_ON_MAX_MS)
        screenOnAllowed = false
    }
    val keepScreenOn = wantScreenOn && screenOnAllowed
    DisposableEffect(rootView, keepScreenOn) {
        rootView.keepScreenOn = keepScreenOn
        onDispose { rootView.keepScreenOn = false }
    }
    // P-26: con la app abierta sin interrupción, el fix único se vuelve a
    // pedir cada SOS_FIX_RETRY_MS (más que los 2 min que dura cada pedido).
    // Solo con la pantalla visible; sin SOS en cola, cada vuelta es una
    // consulta a Room y nada más.
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            while (true) {
                kotlinx.coroutines.delay(SOS_FIX_RETRY_MS)
                viewModel.retryQueuedSos()
            }
        }
    }
    var showBgDialog by remember { mutableStateOf(false) }
    var bgDialogShown by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(isTracking, hasBgPermission) {
        // Una vez por entrada a la pantalla, al arrancar el tracking sin permiso.
        if (isTracking && !hasBgPermission && !bgDialogShown) {
            showBgDialog = true
            bgDialogShown = true
        }
    }
    val openAppSettings: () -> Unit = { com.rusertech.mobile.util.OemUtil.openAppSettings(context) }
    // P-34: en fabricantes que cierran apps en segundo plano (MIUI y otros),
    // un SOS o evento guardado sale recién al abrir la app si el sistema la
    // cerró y no la deja arrancar sola. Se avisa cuando:
    // - hay un evento con posición sin enviar y no hay red;
    // - o lleva más de UNSENT_STUCK_MS sin salir con red (servidor caído);
    // - o la app arrancó y encontró un evento atrasado (lateDelivery): la
    //   prueba de que el sistema la cerró con algo pendiente.
    // P-93: además, si el teléfono se reinició y el seguimiento no volvió
    // solo, y mientras el permiso de autoencendido esté apagado.
    val oldestUnsentAt by viewModel.oldestUnsentAt.collectAsStateWithLifecycle()
    val lateDelivery by viewModel.lateDelivery.collectAsStateWithLifecycle()
    val eventSyncAuthFailed by viewModel.eventSyncAuthFailed.collectAsStateWithLifecycle()
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            while (true) {
                nowMs = System.currentTimeMillis()
                kotlinx.coroutines.delay(UNSENT_CLOCK_TICK_MS)
            }
        }
    }
    // Sin red alcanza con UNSENT_OFFLINE_MIN_MS: un corte de segundos no
    // muestra el aviso ni mueve la pantalla.
    val stuckUnsent = oldestUnsentAt?.let { oldest ->
        nowMs - oldest > if (isOnline) com.rusertech.mobile.data.repository.EventRepository.UNSENT_STUCK_MS else UNSENT_OFFLINE_MIN_MS
    } ?: false
    val oemKillsApps = remember { com.rusertech.mobile.util.OemUtil.needsSpecialSetup() }
    val autostart = com.rusertech.mobile.ui.common.rememberAutostartAllowed()
    val rebootCut by viewModel.rebootCut.collectAsStateWithLifecycle()
    // Con el permiso dado, el corte ya no se repite: el aviso se cierra solo.
    LaunchedEffect(autostart, rebootCut) {
        if (autostart == true && rebootCut?.blocked == true) viewModel.dismissRebootCut()
    }
    // Con la clave rechazada (401) o revocada (403) los eventos tampoco salen,
    // pero la causa es la clave: el ajuste del teléfono no lo resuelve. Se
    // mira el aviso del servicio (en memoria) y la marca persistida del
    // último envío de eventos.
    val backgroundNotice = BackgroundNotice.choose(
        oemKillsApps = oemKillsApps, revoked = accessRevoked,
        credentialProblem = credentialWarning || eventSyncAuthFailed,
        stuckUnsent = stuckUnsent, rebootCut = rebootCut, lateDelivery = lateDelivery, autostart = autostart
    )
    // El aviso aparece arriba de la columna con scroll: si el conductor quedó
    // mirando la parte de abajo, se lleva la vista al aviso. Solo la primera
    // vez por entrada a la pantalla: con la red que va y viene, el contenido
    // no salta bajo el dedo. El permiso apagado no la gasta: está siempre.
    val contentScroll = rememberScrollState()
    var autostartScrollDone by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(backgroundNotice) {
        if (backgroundNotice != null && backgroundNotice != BackgroundNotice.AUTOSTART_OFF && !autostartScrollDone) {
            autostartScrollDone = true
            contentScroll.animateScrollTo(0)
        }
    }

    // C1: si el conductor llegó desde la notificación de reanudación
    // (TrackingResume; tracking pendiente en DataStore, servicio muerto), al
    // pasar a foreground se reanuda solo.
    //
    // UN SOLO intento por entrada a la pantalla: sin este guard, al tocar
    // "Detener" el flow de DataStore emite false unos milisegundos después
    // de que el servicio muere, y el efecto vería (intended=true, running=
    // false) y RELANZARÍA el tracking recién detenido.
    //
    // remember y no rememberSaveable: si el sistema cerró la app, la pantalla
    // vuelve con su estado guardado y es justo cuando hay que reanudar.
    var autoResumeDone by remember { mutableStateOf(false) }
    LaunchedEffect(trackingIntended) {
        if (autoResumeDone) return@LaunchedEffect
        when {
            trackingIntended && !isTracking &&
                com.rusertech.mobile.ui.common.PermissionHandler.hasFineLocation(context) -> {
                autoResumeDone = true
                viewModel.startTracking()
            }
            // Tracking ya corriendo, o intención sin permiso de ubicación:
            // no hay nada que reanudar automáticamente en esta entrada.
            trackingIntended || isTracking -> autoResumeDone = true
        }
    }

    if (showBgDialog) {
        AlertDialog(
            onDismissRequest = { showBgDialog = false },
            title = { Text(stringResource(R.string.permission_background_title), color = TextPrimary) },
            text = { Text(stringResource(R.string.permission_background_message), color = TextSecondary) },
            confirmButton = {
                TextButton(onClick = { showBgDialog = false; openAppSettings() }) {
                    Text(stringResource(R.string.permission_open_settings), color = TechGlowCyan)
                }
            },
            dismissButton = {
                TextButton(onClick = { showBgDialog = false }) {
                    Text(stringResource(R.string.permission_background_later), color = TextMuted)
                }
            },
            containerColor = DeepSpaceTop
        )
    }

    val permissionLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val locGranted = permissions.getOrDefault(android.Manifest.permission.ACCESS_FINE_LOCATION, false) ||
                         permissions.getOrDefault(android.Manifest.permission.ACCESS_COARSE_LOCATION, false)
        if (locGranted) {
            viewModel.startTracking()
        }
    }
    // Lista de permisos de arranque, compartida por el botón y el auto-inicio
    // del Modo Viaje.
    val startPermissions = remember {
        val list = mutableListOf(
            android.Manifest.permission.ACCESS_FINE_LOCATION,
            android.Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            list.add(android.Manifest.permission.POST_NOTIFICATIONS)
        }
        list.toTypedArray()
    }

    // ------------------------------------------------------------------
    // Crear un viaje ES viajar. Al entrar a esta pantalla
    // con un viaje activo y el tracking detenido, el tracking arranca solo
    // (pidiendo permisos si es la primera vez). Antes de este fix, el botón
    // principal con viaje activo SOLO ofrecía finalizar: el Modo Viaje no
    // registraba un solo punto.
    //
    // Guard de UN intento por entrada a la pantalla: al finalizar el viaje,
    // completeTrip detiene el servicio unos milisegundos ANTES de limpiar
    // activeTrip de DataStore — sin el guard, este efecto vería (viaje
    // activo, tracking detenido) en esa ventana y relanzaría el tracking
    // en plena finalización.
    // ------------------------------------------------------------------
    var tripAutoStartDone by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(activeTrip, isTracking, freeAuthorization) {
        if (tripAutoStartDone) return@LaunchedEffect
        // 1.2.0: un seguimiento libre también arranca solo.
        if (activeTrip != null || freeAuthorization) {
            tripAutoStartDone = true
            if (!isTracking) {
                if (com.rusertech.mobile.ui.common.PermissionHandler.hasFineLocation(context)) {
                    viewModel.startTracking()
                } else {
                    permissionLauncher.launch(startPermissions)
                }
            }
        }
    }
    
    // FIX-10: bottom sheet de estados operativos — táctiles grandes, texto
    // claro, ícono por estado. Disponible en Modo Viaje y en Tracking Libre.
    if (showStateSheet) {
        ModalBottomSheet(
            onDismissRequest = { showStateSheet = false },
            containerColor = DeepSpaceTop
        ) {
            Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 32.dp)) {
                Text("¿Cuál es tu situación?", fontSize = 17.sp, fontWeight = FontWeight.W600, color = TextPrimary)
                Spacer(Modifier.height(4.dp))
                Text(
                    "Declarar una parada evita la alerta de seguridad por detención no avisada.",
                    fontSize = 12.sp, color = TextSecondary
                )
                Spacer(Modifier.height(16.dp))
                // Filas COMPACTAS — ícono + título en una
                // línea; la descripción solo en la opción seleccionada. El
                // área táctil se mantiene ≥48 dp (guantes): el padding
                // vertical de 14 dp + la línea de texto lo garantizan.
                DriverState.entries.forEach { state ->
                    val selected = state == driverState
                    // B1: verde = circulando; azul = parada declarada (legítima).
                    val accent = driverStateColor(state)
                    Surface(
                        onClick = {
                            showStateSheet = false
                            // B6: la parada sanitaria pide el lugar antes de
                            // declararse; el destino intermedio ofrece una
                            // referencia opcional en texto libre.
                            when (state) {
                                DriverState.STOPPED_SANITARY -> showSanitaryOptions = true
                                DriverState.STOPPED_WAYPOINT -> showWaypointDialog = true
                                else -> viewModel.declareState(state)
                            }
                        },
                        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp),
                        shape = RoundedCornerShape(12.dp),
                        color = if (selected) accent.copy(alpha = 0.15f) else SurfaceCard,
                        border = BorderStroke(0.5.dp, if (selected) accent else SurfaceBorder)
                    ) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(driverStateIcon(state), fontSize = 18.sp)
                                Spacer(Modifier.width(12.dp))
                                Text(
                                    state.displayName, fontSize = 15.sp,
                                    fontWeight = if (selected) FontWeight.W600 else FontWeight.W500,
                                    color = if (selected) accent else TextPrimary
                                )
                            }
                            if (selected) {
                                Text(
                                    driverStateHint(state), fontSize = 12.sp,
                                    color = TextSecondary,
                                    modifier = Modifier.padding(start = 30.dp, top = 2.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // B6: lugar de la parada sanitaria — viaja en metadata, sin código nuevo.
    if (showSanitaryOptions) {
        AlertDialog(
            onDismissRequest = { showSanitaryOptions = false },
            title = { Text("¿Dónde es la parada?", color = TextPrimary, fontSize = 17.sp) },
            text = {
                Column {
                    listOf(
                        "baño público" to "Baño público",
                        "estación de servicio" to "Estación de servicio",
                        "otro" to "Otro"
                    ).forEach { (value, label) ->
                        TextButton(
                            onClick = {
                                showSanitaryOptions = false
                                viewModel.declareState(
                                    DriverState.STOPPED_SANITARY,
                                    metadata = mapOf("lugar" to value)
                                )
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text(label, color = TextPrimary, fontSize = 15.sp) }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showSanitaryOptions = false }) {
                    Text("Cancelar", color = TextMuted)
                }
            },
            containerColor = DeepSpaceTop
        )
    }

    // Destino intermedio: referencia opcional de hasta 40 caracteres que
    // viaja en Meta ({"referencia":"Depósito Lugano"}). Si el conductor no
    // escribe nada, el evento se registra igual sin metadata.
    if (showWaypointDialog) {
        var waypointRef by remember(showWaypointDialog) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showWaypointDialog = false },
            title = { Text("Destino intermedio", color = TextPrimary, fontSize = 17.sp) },
            text = {
                Column {
                    Text(
                        "¿Alguna referencia del lugar? (opcional)",
                        color = TextSecondary, fontSize = 13.sp
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        value = waypointRef,
                        onValueChange = { waypointRef = it.take(40) },
                        placeholder = { Text("Ej.: Depósito Lugano", color = TextMuted, fontSize = 14.sp) },
                        singleLine = true,
                        supportingText = {
                            Text("${waypointRef.length}/40", color = TextMuted, fontSize = 11.sp)
                        },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = SurfaceInput,
                            unfocusedContainerColor = SurfaceInput,
                            unfocusedBorderColor = SurfaceBorder,
                            focusedBorderColor = TechGlowCyan,
                            focusedTextColor = TextPrimary,
                            unfocusedTextColor = TextPrimary
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showWaypointDialog = false
                    val ref = waypointRef.trim()
                    viewModel.declareState(
                        DriverState.STOPPED_WAYPOINT,
                        metadata = if (ref.isNotBlank()) mapOf("referencia" to ref) else emptyMap()
                    )
                }) { Text("Registrar", color = TechGlowCyan, fontWeight = FontWeight.W600) }
            },
            dismissButton = {
                TextButton(onClick = { showWaypointDialog = false }) {
                    Text("Cancelar", color = TextMuted)
                }
            },
            containerColor = DeepSpaceTop
        )
    }

    // Detener el Tracking Libre = cerrar la sesión: el recorrido deja de
    // mostrarse en el mapa (los datos ya enviados quedan en la plataforma).
    if (showEndFreeDialog) {
        AlertDialog(
            onDismissRequest = { showEndFreeDialog = false },
            title = { Text("Finalizar seguimiento", color = TextPrimary) },
            text = {
                Text(
                    if (deviceMode) "Se cierra este seguimiento. El próximo lo autoriza el operador. " +
                        "Lo que falta enviar sale solo." else
                    "Se cierra la sesión actual: el recorrido deja de mostrarse " +
                        "en el mapa y el próximo seguimiento arranca limpio. " +
                        "Los datos ya enviados quedan guardados en la plataforma.",
                    color = TextSecondary, fontSize = 14.sp
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showEndFreeDialog = false
                    if (deviceMode) viewModel.endSession(onTripFinished) else viewModel.stopTracking()
                }) { Text("Finalizar", color = SOSRed, fontWeight = FontWeight.W600) }
            },
            dismissButton = {
                TextButton(onClick = { showEndFreeDialog = false }) {
                    Text("Cancelar", color = TextMuted)
                }
            },
            containerColor = DeepSpaceTop
        )
    }

    // B7: confirmación de cierre de sesión CON texto — y ejecutando el logout
    // real (purga FIX-7) antes de navegar.
    if (showLogoutDialog) {
        AlertDialog(
            onDismissRequest = { showLogoutDialog = false },
            title = { Text(if (deviceMode) "Finalizar seguimiento" else "Cerrar sesión", color = TextPrimary) },
            text = {
                Text(
                    if (deviceMode) "Se cierra este seguimiento. El próximo lo autoriza el operador. " +
                        "Lo que falta enviar sale solo." else
                    "Se cerrará la sesión de este dispositivo. Lo que falte enviar " +
                        "queda guardado y se envía cuando actives el teléfono.",
                    color = TextSecondary
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showLogoutDialog = false
                    if (deviceMode) {
                        viewModel.endSession(onLogout)
                    } else {
                        viewModel.logout()
                        onLogout()
                    }
                }) { Text(if (deviceMode) "Finalizar" else "Cerrar sesión", color = SOSRed) }
            },
            dismissButton = {
                TextButton(onClick = { showLogoutDialog = false }) {
                    Text("Cancelar", color = TextPrimary)
                }
            },
            containerColor = DeepSpaceTop
        )
    }

    if (showEndTripDialog) {
        AlertDialog(
            onDismissRequest = { showEndTripDialog = false },
            title = { Text("Finalizar Viaje", color = TextPrimary) },
            text = {
                Text(
                    if (deviceMode) "¿Confirmás que finalizás el viaje? El próximo lo autoriza el operador. " +
                        "Sin señal, el cierre se envía apenas vuelva."
                    else "¿Confirmás que finalizás el viaje? Esta acción no se puede deshacer.",
                    color = TextSecondary
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showEndTripDialog = false
                    // I2: completar viaje NO toca la identidad — vuelve a la
                    // selección de modo con la sesión intacta.
                    viewModel.completeTrip(onSuccess = { onTripFinished() })
                }) {
                    Text("Confirmar", color = SOSRed)
                }
            },
            dismissButton = {
                TextButton(onClick = { showEndTripDialog = false }) {
                    Text("Cancelar", color = TextPrimary)
                }
            },
            containerColor = DeepSpaceTop
        )
    }

    Column(
        modifier = Modifier.fillMaxSize().background(deepSpaceGradient()).padding(20.dp).systemBarsPadding(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Contenido informativo con scroll propio; los botones de acción quedan
        // FUERA de esta columna, fijos abajo: en pantallas chicas o con
        // banners activos, "Finalizar Viaje" nunca queda fuera de la vista.
        Column(
            modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(contentScroll),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (accessRevoked) {
                Surface(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                    shape = RoundedCornerShape(10.dp),
                    color = SOSRed.copy(alpha = 0.15f)
                ) {
                    Text("Tu acceso fue desactivado por el operador. Contactalo si es un error.", modifier = Modifier.padding(12.dp), color = SOSRed, fontSize = 12.sp)
                }
            }
            if (credentialWarning && !accessRevoked) {
                Surface(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                    shape = RoundedCornerShape(10.dp),
                    color = WarningAmber.copy(alpha = 0.15f)
                ) {
                    Text(
                        if (deviceMode) "El servidor no reconoce este teléfono. El seguimiento se sigue guardando; avisá al operador."
                        else "Tu API Key no es válida. El tracking sigue activo y guardando localmente.",
                        modifier = Modifier.padding(12.dp), color = WarningAmber, fontSize = 12.sp)
                }
            }
            // Ubicación del teléfono apagada: no llega ningún fix. Tap → ajustes
            // de ubicación del sistema.
            if (!locationEnabled) {
                Surface(
                    onClick = {
                        runCatching {
                            context.startActivity(android.content.Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                        }
                    },
                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                    shape = RoundedCornerShape(10.dp),
                    color = SOSRed.copy(alpha = 0.18f)
                ) {
                    Text(
                        stringResource(R.string.location_off_banner),
                        modifier = Modifier.padding(12.dp), color = SOSRed, fontSize = 13.sp, fontWeight = FontWeight.W600
                    )
                }
            }
            // P-34 y P-93: el teléfono no deja trabajar a la app en segundo
            // plano. Tap → el ajuste que lo resuelve.
            backgroundNotice?.let { notice ->
                BackgroundNoticeBanner(
                    notice, autostart, rebootCut,
                    onDismiss = when (notice) {
                        BackgroundNotice.REBOOT_CUT, BackgroundNotice.REBOOT_LOCKED -> viewModel::dismissRebootCut
                        BackgroundNotice.LATE -> viewModel::dismissLateDelivery
                        else -> null
                    }
                )
            }
            // C1: advertencia SIEMPRE visible mientras falte "Permitir todo el
            // tiempo". Tap → Settings de la app.
            if (!hasBgPermission) {
                Surface(
                    onClick = openAppSettings,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                    shape = RoundedCornerShape(10.dp),
                    color = WarningAmber.copy(alpha = 0.15f)
                ) {
                    Text(
                        stringResource(R.string.permission_background_banner),
                        modifier = Modifier.padding(12.dp), color = WarningAmber, fontSize = 12.sp
                    )
                }
            }
            // 1.3.0: foto y nombre del conductor, en una línea chica.
            com.rusertech.mobile.ui.common.DriverBadge(
                driverName, driverPhotoAt, Modifier.fillMaxWidth().padding(bottom = 6.dp), reserveSpace = true
            )
            // Header
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Text(if (activeTrip != null) "VIAJE ACTIVO" else "SEGUIMIENTO LIBRE", fontSize = 17.sp, fontWeight = FontWeight.W500, color = if (activeTrip != null) TechGlowCyan else TextPrimary)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusBadge(if (isTracking) stringResource(R.string.tracking_active) else stringResource(R.string.tracking_stopped),
                        if (isTracking) SuccessGreen else TextMuted)
                    Spacer(Modifier.width(8.dp))
                    // Solo permitimos logout si no hay viaje activo. Si hay viaje activo, obligamos a cerrarlo.
                    // B7: abre la confirmación con texto (antes navegaba directo
                    // SIN ejecutar el logout real — la purga nunca corría).
                    if (activeTrip == null) {
                        IconButton(onClick = { showLogoutDialog = true }) { Icon(Icons.AutoMirrored.Filled.ExitToApp, if (deviceMode) "Finalizar seguimiento" else "Cerrar sesión", tint = TextSecondary) }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            
            // Información del Viaje (si existe)
            activeTrip?.let { trip ->
                Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = SurfaceCard),
                    shape = RoundedCornerShape(14.dp), border = BorderStroke(0.5.dp, TechGlowCyan.copy(alpha=0.5f))) {
                    Column(Modifier.padding(14.dp)) {
                        // ID completo del viaje: es el mismo que figura como
                        // "Viaje" en los emails de eventos y en el servidor, para
                        // que conductor y operador hablen del mismo viaje.
                        Text("ID de viaje", fontSize = 11.sp, color = TextMuted)
                        Text(trip.tripId, fontSize = 12.sp, color = TextSecondary,
                            fontFamily = FontFamily.Monospace)
                        Spacer(Modifier.height(8.dp))
                        // Recuperado del servidor puede venir sin recorrido.
                        if (trip.origin.isNotBlank()) {
                            Text("Origen: ${trip.origin}", fontSize = 13.sp, color = TextPrimary)
                            Spacer(Modifier.height(4.dp))
                        }
                        if (trip.destination.isNotBlank()) {
                            Text("Destino: ${trip.destination}", fontSize = 13.sp, color = TextPrimary)
                        }
                        if (trip.cargoType.isNotBlank()) {
                            Spacer(Modifier.height(4.dp))
                            Text("Carga: ${trip.cargoType}", fontSize = 12.sp, color = TextSecondary)
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }

            // FIX-10: estado operativo — siempre visible; tap abre el selector.
            // Disponible con tracking activo, en Modo Viaje y en Tracking Libre.
            if (isTracking) {
                // B1: parada DECLARADA = azul (legítima); el ámbar queda reservado
                // para la señal de seguridad (MOB_STOP, parada NO declarada).
                val stateAccent = driverStateColor(driverState)
                Surface(
                    onClick = { showStateSheet = true },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = if (driverState.isDeclaredStop) stateAccent.copy(alpha = 0.12f) else SurfaceCard,
                    border = BorderStroke(0.5.dp, if (driverState.isDeclaredStop) stateAccent else SurfaceBorder)
                ) {
                    Column {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(driverStateIcon(driverState), fontSize = 18.sp)
                                Spacer(Modifier.width(10.dp))
                                Column {
                                    Text("Estado", fontSize = 11.sp, color = TextMuted)
                                    Text(
                                        driverState.displayName, fontSize = 14.sp, fontWeight = FontWeight.W600,
                                        color = if (driverState.isDeclaredStop) stateAccent else TextPrimary
                                    )
                                }
                            }
                            Text("Cambiar", fontSize = 12.sp, color = TechGlowCyan, fontWeight = FontWeight.W500)
                        }
                        // A4: con una parada declarada, volver a "En
                        // viaje" es UN toque — sin abrir el selector. El conductor
                        // se olvida siempre, y mientras tanto el MOB_STOP
                        // automático queda suprimido (se pierde la señal de
                        // seguridad). El auto-resume por movimiento sigue como red.
                        if (driverState.isDeclaredStop) {
                            HorizontalDivider(thickness = 0.5.dp, color = SurfaceBorder)
                            TextButton(
                                onClick = { viewModel.declareState(DriverState.EN_ROUTE) },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    "▶  Reanudar viaje",
                                    fontSize = 14.sp, fontWeight = FontWeight.W600, color = TechGlowCyan
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }

            // Velocímetro
            // P-94: sin posición nueva, el tablero no puede parecer al día.
            val fixAgeS = remember(nowMs, lastLocation) { viewModel.fixAgeSeconds() }
            val staleFixMin = if (isTracking) FixStaleness.staleMinutes(lastLocation != null, fixAgeS) else null
            val speedUnknown = staleFixMin != null || (isTracking && !locationEnabled)
            Box(modifier = Modifier.size(140.dp).border(3.dp,
                if (isTracking) techGlowGradient() else Brush.linearGradient(listOf(SurfaceBorder, SurfaceBorder)), CircleShape),
                contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    // Con la posición vieja la velocidad no se sabe.
                    val kmh = lastLocation?.let { (it.speed * 3.6f).toInt() } ?: 0
                    Text(if (speedUnknown) "–" else "$kmh", fontSize = 40.sp, fontWeight = FontWeight.W500, color = TextPrimary)
                    Text("km/h", fontSize = 13.sp, color = TextSecondary)
                }
            }
            Spacer(Modifier.height(20.dp))
            // Card de estado
            Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = SurfaceCard),
                shape = RoundedCornerShape(14.dp), border = BorderStroke(0.5.dp, SurfaceBorder)) {
                Column(Modifier.padding(14.dp)) {
                    StatusRow("GPS", lastLocation != null && locationEnabled, "Precisión ${lastLocation?.accuracy?.toInt() ?: 0}m", if (locationEnabled) "Buscando señal" else stringResource(R.string.location_off_short),
                        warnText = staleFixMin?.let {
                            if (it > 0) stringResource(R.string.gps_stale, it) else stringResource(R.string.gps_stale_unknown)
                        })
                    StatusRow("Red", isOnline, "Conectado", "Sin conexión")
                    StatusRow("Tracking", isTracking, "Activo", "Detenido")
                    StatusRow("Batería", battery > 20, "$battery%", "$battery% (baja)")
                    // B4: distancia recorrida desde que arrancó el seguimiento.
                    if (isTracking || sessionDistanceM > 0f) {
                        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), Arrangement.SpaceBetween) {
                            Text("Distancia", fontSize = 13.sp, color = TextSecondary)
                            Text(
                                if (sessionDistanceM >= 1000f) "%.1f km".format(sessionDistanceM / 1000f)
                                else "${sessionDistanceM.toInt()} m",
                                fontSize = 13.sp, color = TextPrimary
                            )
                        }
                    }
                    // "Última posición": la dirección resuelta vive DENTRO de la
                    // caja de datos, debajo de la distancia — es parte de la
                    // información de la sesión, no un texto suelto. Si el
                    // geocoding no resolvió, coordenadas: el dato nunca
                    // desaparece por un fallo de red.
                    lastLocation?.let { loc ->
                        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                            Text("Última posición", fontSize = 13.sp, color = TextSecondary)
                            Spacer(Modifier.height(2.dp))
                            val address = currentAddress
                            if (address != null) {
                                Text(address, fontSize = 13.sp, color = TextPrimary)
                            } else {
                                Text(
                                    "${"%.6f".format(loc.latitude)}, ${"%.6f".format(loc.longitude)}",
                                    fontFamily = FontFamily.Monospace, fontSize = 12.sp, color = TextPrimary
                                )
                            }
                        }
                    }
                    // La fila está siempre presente: si apareciera solo con
                    // pendientes, cada envío la mostraría y ocultaría, y el
                    // contenido de abajo (botón Finalizar) saltaría de lugar.
                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), Arrangement.SpaceBetween) {
                        Text("Puntos pendientes", fontSize = 13.sp, color = TextSecondary)
                        Text(
                            "$pendingCount", fontSize = 13.sp,
                            color = if (pendingCount > 0) WarningAmber else TextMuted
                        )
                    }
                    // En custodia no: el SOS silencioso reinicia la cuenta y la delataría.
                    if (!isCustody) TimersRows(viewModel, isOnline)
                }
            }
        }
        Spacer(Modifier.height(12.dp))

        // Botones de acción
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = onNavigateToEvents, modifier = Modifier.weight(1f).height(48.dp),
                shape = RoundedCornerShape(12.dp), border = BorderStroke(0.5.dp, SurfaceBorder),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = TextPrimary)) {
                Icon(Icons.Default.Notifications, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp))
                Text("Eventos", fontSize = 13.sp)
            }
            OutlinedButton(onClick = onNavigateToMap, modifier = Modifier.weight(1f).height(48.dp),
                shape = RoundedCornerShape(12.dp), border = BorderStroke(0.5.dp, SurfaceBorder),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = TextPrimary)) {
                Icon(Icons.Default.LocationOn, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp))
                Text("Mapa", fontSize = 13.sp)
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = onNavigateToAttachments, modifier = Modifier.weight(1f).height(48.dp),
                shape = RoundedCornerShape(12.dp), border = BorderStroke(0.5.dp, SurfaceBorder),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = TextPrimary),
                contentPadding = PaddingValues(horizontal = 8.dp)) {
                Icon(Icons.Default.PhotoCamera, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp))
                Text("Fotos de carga", fontSize = 13.sp, lineHeight = 15.sp, maxLines = 2)
            }
            OutlinedButton(onClick = onNavigateToMetrics, modifier = Modifier.weight(1f).height(48.dp),
                shape = RoundedCornerShape(12.dp), border = BorderStroke(0.5.dp, SurfaceBorder),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = TextPrimary),
                contentPadding = PaddingValues(horizontal = 8.dp)) {
                Icon(Icons.Default.Insights, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp))
                Text("Métricas & Verificaciones", fontSize = 13.sp, lineHeight = 15.sp, maxLines = 2)
            }
        }
        Spacer(Modifier.height(10.dp))
        
        // Botón principal: tres estados con viaje.
        //   viaje + trackeando        → "Finalizar Viaje" (rojo)
        //   viaje + NO trackeando     → "Reanudar seguimiento" (glow): el
        //     servicio murió (kill OEM, etc.) — reinicia el tracking SIN
        //     tocar el viaje. Para finalizar en este estado: reanudar y
        //     después finalizar (decisión del fix: nunca finalizar a ciegas).
        //   sin viaje                 → Tracking Libre como siempre
        // A la izquierda, el botón de pánico: siempre visible, en la zona fija
        // y al alcance del pulgar. Con el botón principal en modo "terminar"
        // (Finalizar / Detener), este va delineado en rojo y no relleno, para
        // que no se confunda con el SOS.
        Row(Modifier.fillMaxWidth().height(60.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            // Pasada la confirmación, un SOS sin ubicación se sigue mostrando
            // ("Guardado" o "Salió · sin ubicación") hasta mandar una posición:
            // el operador todavía no sabe dónde está el conductor.
            // Custodia: el SOS es silencioso, tampoco se muestra.
            val shownSos = sosResult
                ?: when (sosWithoutPosition.takeIf { !isCustody }) {
                    com.rusertech.mobile.data.repository.EventRepository.SosWithoutPosition.UNSENT ->
                        com.rusertech.mobile.data.repository.SosRepository.Result.QUEUED_NO_POSITION
                    com.rusertech.mobile.data.repository.EventRepository.SosWithoutPosition.SENT ->
                        com.rusertech.mobile.data.repository.SosRepository.Result.SENT_NO_POSITION
                    null -> null
                }
            val (sosLabel, sosHint) = sosButtonText(
                shownSos, stringResource(R.string.sos_short), stringResource(R.string.sos_hold_short)
            )
            SosHoldButton(
                label = sosLabel,
                hint = sosHint,
                onTrigger = { viewModel.fireSos() },
                modifier = Modifier.width(116.dp).fillMaxHeight(),
                // Los textos de confirmación ("Guardado") van un punto más
                // chicos: con la fuente grande del sistema tienen que entrar
                // en los 116 dp.
                labelSize = if (shownSos == null) 20.sp else 18.sp,
                hintWarning = sosHintIsWarning(shownSos)
            )
            val endMode = !accessRevoked && isTracking
            Box(modifier = Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(14.dp))
                .background(
                    when {
                        accessRevoked -> androidx.compose.ui.graphics.SolidColor(SurfaceCard)
                        !isTracking -> techGlowGradient()
                        else -> androidx.compose.ui.graphics.SolidColor(SOSRed.copy(alpha = 0.12f))
                    }
                )
                .then(if (endMode) Modifier.border(1.5.dp, SOSRed, RoundedCornerShape(14.dp)) else Modifier)
                .clickable(enabled = !accessRevoked || canReactivate) {
                    when {
                        canReactivate -> showReactivateDialog = true
                        activeTrip != null && isTracking -> showEndTripDialog = true
                        activeTrip != null -> {
                            // Reanudar sin tocar el viaje
                            if (com.rusertech.mobile.ui.common.PermissionHandler.hasFineLocation(context)) {
                                viewModel.startTracking()
                            } else {
                                permissionLauncher.launch(startPermissions)
                            }
                        }
                        // Detener el Tracking Libre cierra la sesión: se confirma.
                        isTracking -> showEndFreeDialog = true
                        else -> permissionLauncher.launch(startPermissions)
                    }
                },
                contentAlignment = Alignment.Center) {
                Text(
                    when {
                        canReactivate -> "Volver a activar"
                        accessRevoked -> "Acceso desactivado"
                        activeTrip != null && isTracking -> "Finalizar Viaje"
                        activeTrip != null -> "Reanudar seguimiento"
                        isTracking -> "Finalizar seguimiento"
                        else -> "Iniciar Seguimiento Libre"
                    },
                    fontSize = 15.sp, fontWeight = FontWeight.W600,
                    textAlign = TextAlign.Center,
                    color = if (canReactivate) TextPrimary else if (accessRevoked) TextMuted else if (!isTracking) IconOnGlow else SOSRed
                )
            }
        }
        // Versión instalada al pie: soporte y auditoría identifican el build
        // sin abrir Ajustes del sistema.
        Text(
            stringResource(R.string.app_version_label, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            fontSize = 11.sp, color = TextMuted,
            textAlign = TextAlign.Center
        )
    }
}

// FIX-10: ícono y ayuda por estado operativo (emoji: sin assets nuevos).
private fun driverStateIcon(state: DriverState): String = when (state) {
    DriverState.EN_ROUTE -> "🚚"
    DriverState.STOPPED_WAYPOINT -> "📍"
    DriverState.STOPPED_AUTHORIZED -> "🅿️"
    DriverState.STOPPED_SANITARY -> "🚻"
}

private fun driverStateHint(state: DriverState): String = when (state) {
    DriverState.EN_ROUTE -> "Circulando hacia el destino"
    DriverState.STOPPED_WAYPOINT -> "Llegué a un destino intermedio"
    DriverState.STOPPED_AUTHORIZED -> "Parada autorizada por el operador"
    DriverState.STOPPED_SANITARY -> "Parada breve por necesidad"
}

@Composable private fun IdentityChip(label: String, value: String, modifier: Modifier) {
    Surface(modifier, RoundedCornerShape(8.dp), color = SurfaceInput) {
        Column(Modifier.padding(10.dp)) {
            Text(label, fontSize = 11.sp, color = TextMuted)
            Text(value, fontSize = 14.sp, fontWeight = FontWeight.W500, color = TextPrimary)
        }
    }
}

/**
 * Timers de control, en chico: TGEN (próximo registro, 30 s) y TDESP (próximo
 * despacho, 5 s). Llevan su propio reloj para que el resto de la pantalla no
 * se vuelva a dibujar cada segundo. Sin red no hay próximo envío: "–".
 */
@Composable private fun TimersRows(viewModel: TrackingViewModel, isOnline: Boolean) {
    var seconds by remember { mutableStateOf(viewModel.recordCountdown() to viewModel.dispatchCountdown()) }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            while (true) {
                seconds = viewModel.recordCountdown() to viewModel.dispatchCountdown()
                kotlinx.coroutines.delay(TIMERS_TICK_MS)
            }
        }
    }
    for ((label, left) in listOf(
        stringResource(R.string.timer_record) to seconds.first,
        stringResource(R.string.timer_dispatch) to seconds.second.takeIf { isOnline }
    )) {
        Row(Modifier.fillMaxWidth().padding(vertical = 1.dp), Arrangement.SpaceBetween) {
            Text(label, fontSize = 10.sp, color = TextSecondary)
            Text(left?.let { "$it s" } ?: "–", fontSize = 10.sp, fontFamily = FontFamily.Monospace, color = TextSecondary)
        }
    }
}

/** [warnText]: estado intermedio, en ámbar; tiene prioridad sobre [okText]. */
@Composable private fun StatusRow(label: String, ok: Boolean, okText: String, badText: String, warnText: String? = null) {
    val color = when { !ok -> SOSRed; warnText != null -> WarningAmber; else -> SuccessGreen }
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Text(label, fontSize = 13.sp, color = TextSecondary)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(7.dp).background(color, CircleShape))
            Spacer(Modifier.width(6.dp))
            Text(if (ok) warnText ?: okText else badText, fontSize = 13.sp, color = color)
        }
    }
}

@Composable private fun StatusBadge(text: String, color: Color) {
    Surface(shape = RoundedCornerShape(20.dp), color = color.copy(alpha = 0.15f)) {
        Text(text, Modifier.padding(horizontal = 10.dp, vertical = 4.dp), fontSize = 11.sp, color = color, fontWeight = FontWeight.W500)
    }
}
