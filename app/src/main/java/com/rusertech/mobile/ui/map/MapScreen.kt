package com.rusertech.mobile.ui.map

import android.Manifest
import android.content.pm.PackageManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.widget.Toast
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.graphics.toArgb
import com.rusertech.mobile.R
import com.rusertech.mobile.domain.model.EventType
import com.rusertech.mobile.ui.theme.*
import com.rusertech.mobile.service.TrackingService
import com.rusertech.mobile.util.eventSubtype
import org.osmdroid.events.MapListener
import org.osmdroid.events.ScrollEvent
import org.osmdroid.events.ZoomEvent
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import org.osmdroid.views.overlay.infowindow.BasicInfoWindow
import org.osmdroid.views.overlay.mylocation.MyLocationNewOverlay

// Espaciado de las flechas de sentido sobre el rastro, en metros de recorrido.
// Una flecha por punto satura el mapa; cada ~150 m se lee el sentido sin ruido.
private const val TRAIL_ARROW_SPACING_M = 150.0

// Por debajo de este zoom el círculo de precisión no se dibuja: sus píxeles
// cubren cientos de metros y el conjunto se lee como un ícono corrido de su
// posición real.
private const val MIN_ZOOM_FOR_ACCURACY_CIRCLE = 13.0

// Techo de marcadores de la capa "Puntos" (rendimiento de osmdroid).
private const val MAX_REPORT_POINTS = 1500

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MapScreen(onBack: () -> Unit, viewModel: MapViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val searchResults by viewModel.searchResults.collectAsStateWithLifecycle()
    val destination by viewModel.destination.collectAsStateWithLifecycle()
    val routePoints by viewModel.routePoints.collectAsStateWithLifecycle()
    // B3: rastro del recorrido + eventos sobre él
    val showTrail by viewModel.showTrail.collectAsStateWithLifecycle()
    val trailPoints by viewModel.trailPoints.collectAsStateWithLifecycle()
    val trailEvents by viewModel.trailEvents.collectAsStateWithLifecycle()
    // Capa opcional con cada posición reportada (cruda) del recorrido.
    val showPoints by viewModel.showPoints.collectAsStateWithLifecycle()
    // Error de búsqueda/ruta visible para el conductor (nunca catch mudo).
    val mapError by viewModel.mapError.collectAsStateWithLifecycle()

    var hasLocationPermission by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED)
    }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasLocationPermission = granted
    }

    LaunchedEffect(Unit) {
        if (!hasLocationPermission) {
            launcher.launch(Manifest.permission.ACCESS_FINE_LOCATION)
        }
    }

    // Subscribe to location updates
    LaunchedEffect(Unit) {
        TrackingService.lastLocation.collect { loc ->
            if (loc != null) viewModel.updateCurrentLocation(loc)
        }
    }

    var isMapCentered by remember { mutableStateOf(false) }
    var mapInstance by remember { mutableStateOf<MapView?>(null) }
    var sharingMap by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val currentLocation by viewModel.currentLocation.collectAsStateWithLifecycle()

    LaunchedEffect(currentLocation) {
        if (!isMapCentered && currentLocation != null) {
            mapInstance?.controller?.animateTo(currentLocation, 16.0, 1000L)
            isMapCentered = true
        }
    }

    Box(Modifier.fillMaxSize().background(DeepSpaceTop).systemBarsPadding()) {
        // Map View (Bottom Layer)
        Box(Modifier.fillMaxSize()) {
            if (hasLocationPermission) {
                AndroidView(
                    factory = { ctx ->
                        MapView(ctx).apply {
                            mapInstance = this
                            setTileSource(TileSourceFactory.MAPNIK)
                            setMultiTouchControls(true)
                            controller.setZoom(15.0)
                            
                            val locationOverlay = MyLocationNewOverlay(this)
                            locationOverlay.enableMyLocation()
                            locationOverlay.enableFollowLocation()

                            // B2: marcador de posición con el gradiente Tech
                            // Glow de la marca (verde→menta→azul) + pin, en
                            // vez del cyan hardcodeado fuera de paleta.
                            val glowShader = android.graphics.LinearGradient(
                                4f, 4f, 44f, 44f,
                                intArrayOf(TechGlowGreen.toArgb(), TechGlowCyan.toArgb(), TechGlowBlue.toArgb()),
                                null, android.graphics.Shader.TileMode.CLAMP
                            )
                            val personBmp = android.graphics.Bitmap.createBitmap(48, 48, android.graphics.Bitmap.Config.ARGB_8888)
                            android.graphics.Canvas(personBmp).apply {
                                drawCircle(24f, 24f, 20f, android.graphics.Paint().apply { shader = glowShader; isAntiAlias = true; style = android.graphics.Paint.Style.FILL })
                                drawCircle(24f, 24f, 20f, android.graphics.Paint().apply { color = DeepSpaceTop.toArgb(); isAntiAlias = true; style = android.graphics.Paint.Style.STROKE; strokeWidth = 3f })
                                // Pin interior: cabeza + punta, en Deep Space para contraste
                                drawCircle(24f, 19f, 6f, android.graphics.Paint().apply { color = DeepSpaceTop.toArgb(); isAntiAlias = true; style = android.graphics.Paint.Style.FILL })
                                val pinPath = android.graphics.Path().apply { moveTo(18f, 22f); lineTo(30f, 22f); lineTo(24f, 35f); close() }
                                drawPath(pinPath, android.graphics.Paint().apply { color = DeepSpaceTop.toArgb(); isAntiAlias = true; style = android.graphics.Paint.Style.FILL })
                            }

                            val arrowBmp = android.graphics.Bitmap.createBitmap(60, 60, android.graphics.Bitmap.Config.ARGB_8888)
                            android.graphics.Canvas(arrowBmp).apply {
                                val path = android.graphics.Path().apply { moveTo(30f, 0f); lineTo(60f, 60f); lineTo(30f, 45f); lineTo(0f, 60f); close() }
                                drawPath(path, android.graphics.Paint().apply {
                                    shader = android.graphics.LinearGradient(0f, 0f, 60f, 60f,
                                        intArrayOf(TechGlowGreen.toArgb(), TechGlowCyan.toArgb(), TechGlowBlue.toArgb()),
                                        null, android.graphics.Shader.TileMode.CLAMP)
                                    isAntiAlias = true; style = android.graphics.Paint.Style.FILL
                                })
                                drawPath(path, android.graphics.Paint().apply { color = DeepSpaceTop.toArgb(); isAntiAlias = true; style = android.graphics.Paint.Style.STROKE; strokeWidth = 3f })
                            }

                            // setDirectionArrow(person, arrow) está deprecado
                            // en osmdroid 6.1 — reemplazo directo por los
                            // setters separados vigentes.
                            locationOverlay.setPersonIcon(personBmp)
                            locationOverlay.setDirectionIcon(arrowBmp)
                            // El hotspot por defecto del overlay corresponde
                            // al bitmap de persona de osmdroid (ancla fuera
                            // del centro). Con un ícono propio 48×48 centrado,
                            // sin esta corrección el dibujo queda corrido de
                            // la posición real — y el corrimiento, fijo en
                            // píxeles, se vuelve evidente al alejar el zoom.
                            locationOverlay.setPersonHotspot(24f, 24f)

                            // Círculo de precisión solo con zoom cercano: a
                            // zoom bajo sus píxeles cubren cientos de metros
                            // y confunden más de lo que informan.
                            locationOverlay.isDrawAccuracyEnabled =
                                zoomLevelDouble >= MIN_ZOOM_FOR_ACCURACY_CIRCLE
                            addMapListener(object : MapListener {
                                override fun onZoom(event: ZoomEvent?): Boolean {
                                    locationOverlay.isDrawAccuracyEnabled =
                                        (event?.zoomLevel ?: 0.0) >= MIN_ZOOM_FOR_ACCURACY_CIRCLE
                                    return false
                                }
                                override fun onScroll(event: ScrollEvent?): Boolean = false
                            })

                            overlays.add(locationOverlay)
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                    update = { map ->
                        val myLoc = map.overlays.filterIsInstance<MyLocationNewOverlay>().firstOrNull()
                        map.overlays.clear()
                        if (myLoc != null) map.overlays.add(myLoc)

                        // Popup con superficie propia (tokens del proyecto) —
                        // compartido por todos los marcadores del mapa en vez
                        // del bubble blanco por defecto de osmdroid.
                        val popup = BasicInfoWindow(R.layout.map_event_popup, map)
                        // Posición de la capa "Puntos" en la pila de overlays:
                        // encima de la línea del trazo, debajo de flechas y
                        // marcadores (se fija al agregar el trazo).
                        var pointsLayerIndex = map.overlays.size

                        // B3: rastro del recorrido desde Room + marcadores de
                        // estado/evento con la semántica de color de B1.
                        // Trazo en Deep Space: contrasta sobre los tiles claros
                        // y reserva los acentos Tech Glow para posición,
                        // eventos y flechas de sentido.
                        // Sin los latidos: repiten una posición vieja (la de
                        // ayer, en un arranque sin GPS) y no son recorrido.
                        val route = trailPoints.filter { !it.isHeartbeat }
                        if (showTrail && route.size > 1) {
                            val trail = Polyline(map)
                            // El TRAZO usa la geometría suavizada (solo
                            // presentación); flechas y marcadores usan los
                            // puntos CRUDOS: el recorrido es evidencia.
                            trail.setPoints(TrailGeometry.smooth(route.map { it.point }))
                            trail.outlinePaint.color = DeepSpaceTop.toArgb()
                            trail.outlinePaint.strokeWidth = 8f
                            trail.infoWindow = null
                            map.overlays.add(trail)
                            pointsLayerIndex = map.overlays.size

                            // Flechas de sentido de circulación, espaciadas por
                            // distancia recorrida. Al tocarlas muestran la
                            // fecha/hora del tramo, como los eventos.
                            val arrowIcon = android.graphics.drawable.BitmapDrawable(
                                map.context.resources, trailArrowBitmap()
                            )
                            var sinceArrowM = 0.0
                            for (i in 1 until route.size) {
                                sinceArrowM += route[i - 1].point.distanceToAsDouble(route[i].point)
                                if (sinceArrowM >= TRAIL_ARROW_SPACING_M) {
                                    sinceArrowM = 0.0
                                    val arrow = Marker(map)
                                    arrow.position = route[i].point
                                    arrow.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                                    arrow.icon = arrowIcon
                                    // bearingTo devuelve grados horarios desde el
                                    // norte; Marker.rotation gira antihorario →
                                    // signo invertido. Si en dispositivo las
                                    // flechas apuntan espejadas, es este signo.
                                    arrow.rotation = -route[i - 1].point.bearingTo(route[i].point).toFloat()
                                    arrow.title = "Sentido de marcha"
                                    arrow.snippet = formatEventTime(route[i].timestamp)
                                    arrow.infoWindow = popup
                                    map.overlays.add(arrow)
                                }
                            }

                            // Inicio del rastro y última posición registrada,
                            // cada uno con su fecha/hora.
                            val start = Marker(map)
                            start.position = route.first().point
                            start.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                            start.icon = android.graphics.drawable.BitmapDrawable(
                                map.context.resources, trailStartBitmap()
                            )
                            start.title = "Inicio del recorrido"
                            start.snippet = formatEventTime(route.first().timestamp)
                            start.infoWindow = popup
                            map.overlays.add(start)

                            val last = Marker(map)
                            last.position = route.last().point
                            last.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                            last.icon = android.graphics.drawable.BitmapDrawable(
                                map.context.resources, trailLastBitmap()
                            )
                            last.title = "Última posición"
                            last.snippet = formatEventTime(route.last().timestamp)
                            // Tercera línea del popup: destaca que este es el
                            // dato más reciente, no un marcador más.
                            last.subDescription = "El punto más reciente del recorrido"
                            last.infoWindow = popup
                            map.overlays.add(last)
                        }
                        // Capa "Puntos": cada posición reportada, CRUDA, con
                        // su hora, velocidad y precisión al tocarla. Se inserta
                        // encima de la línea y debajo de flechas, eventos e
                        // inicio/última posición. Con recorridos muy largos se
                        // muestra uno de cada N para no degradar el mapa (el
                        // trazo sigue completo).
                        if (showPoints && trailPoints.isNotEmpty()) {
                            val dotIcon = android.graphics.drawable.BitmapDrawable(
                                map.context.resources, reportPointBitmap()
                            )
                            val step = (trailPoints.size / MAX_REPORT_POINTS) + 1
                            trailPoints.forEachIndexed { i, tp ->
                                if (i % step != 0) return@forEachIndexed
                                val m = Marker(map)
                                m.position = tp.point
                                m.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                                m.icon = dotIcon
                                m.title = if (tp.isHeartbeat) "Señal de presencia" else "Posición reportada"
                                m.snippet = formatEventTime(tp.timestamp)
                                m.subDescription = listOfNotNull(
                                    tp.speedKmh?.let { "${it.toInt()} km/h" },
                                    tp.accuracyM?.let { "precisión ${it.toInt()} m" }
                                ).joinToString(" · ").ifBlank { null }
                                m.infoWindow = popup
                                map.overlays.add(pointsLayerIndex++, m)
                            }
                        }
                        if (showTrail) {
                            trailEvents.forEach { ev ->
                                val m = Marker(map)
                                m.position = GeoPoint(ev.latitude, ev.longitude)
                                m.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                                m.icon = android.graphics.drawable.BitmapDrawable(
                                    map.context.resources,
                                    eventDotBitmap(eventColor(ev.type).toArgb())
                                )
                                // Popup: tipo + sub-tipo de la metadata
                                // ("Checkpoint · Control policial") y fecha/hora.
                                val subtype = eventSubtype(ev.metadataJson)
                                m.title = (EventType.fromCode(ev.type)?.displayName ?: ev.type) +
                                    (subtype?.let { " · $it" } ?: "")
                                m.snippet = formatEventTime(ev.timestamp)
                                m.infoWindow = popup
                                map.overlays.add(m)
                            }
                        }

                        destination?.let { dest ->
                            val marker = Marker(map)
                            marker.position = dest
                            marker.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
                            marker.title = "Destino"
                            marker.infoWindow = popup
                            map.overlays.add(marker)
                        }

                        if (routePoints.isNotEmpty()) {
                            val polyline = Polyline(map)
                            polyline.setPoints(routePoints)
                            // B2: ruta sugerida en azul de paleta — distinta del
                            // rastro real (verde-menta) para no confundirlos.
                            // Item 7: setters color/width deprecados → outlinePaint
                            // (igual que el rastro de B3).
                            polyline.outlinePaint.color = TechGlowBlue.toArgb()
                            polyline.outlinePaint.strokeWidth = 10f
                            map.overlays.add(polyline)

                            if (routePoints.size > 1) {
                                val boundingBox = org.osmdroid.util.BoundingBox.fromGeoPoints(routePoints)
                                map.zoomToBoundingBox(boundingBox, true, 100)
                            }
                        } else if (destination != null) {
                            map.controller.animateTo(destination, 16.0, 1000L)
                        }

                        map.invalidate()
                    }
                )

                // FAB "Ubicarme" — B2: antes dependía SOLO de la posición que
                // llega por TrackingService (null con el tracking detenido →
                // el botón "no funcionaba"). Fallback al fix propio del
                // overlay de osmdroid, que vive aunque el servicio no corra.
                FloatingActionButton(
                    onClick = {
                        val overlayFix = mapInstance?.overlays
                            ?.filterIsInstance<MyLocationNewOverlay>()
                            ?.firstOrNull()?.myLocation
                        val target = currentLocation ?: overlayFix
                        target?.let { mapInstance?.controller?.animateTo(it, 16.0, 1000L) }
                    },
                    modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp).padding(bottom = 32.dp),
                    containerColor = TechGlowCyan
                ) {
                    Icon(androidx.compose.material.icons.Icons.Default.LocationOn, "Ubicarme", tint = Color.Black)
                }

            } else {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("Se requiere permiso de ubicación para ver el mapa", color = TextMuted)
                }
            }
        }

        // Header / Search Bar & Dropdown (Top Layer)
        Column(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().padding(16.dp).background(DeepSpaceTop.copy(alpha = 0.8f), RoundedCornerShape(12.dp)), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Volver", tint = TechGlowCyan) }
                Spacer(Modifier.width(8.dp))
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { viewModel.onSearchQueryChange(it) },
                    placeholder = { Text("Buscar destino...", color = TextMuted) },
                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = SurfaceInput,
                        unfocusedContainerColor = SurfaceInput,
                        unfocusedBorderColor = SurfaceBorder,
                        focusedBorderColor = TechGlowCyan,
                        focusedTextColor = TextPrimary,
                        unfocusedTextColor = TextPrimary
                    ),
                    shape = RoundedCornerShape(12.dp),
                    singleLine = true,
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = TextMuted) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty() || destination != null) {
                            IconButton(onClick = { viewModel.clearDestination() }) {
                                Icon(Icons.Default.Clear, contentDescription = "Limpiar", tint = TextMuted)
                            }
                        }
                    }
                )
                // Compartir el mapa tal como se ve (con el recorrido) como imagen.
                IconButton(
                    onClick = {
                        val map = mapInstance
                        if (map == null || map.width == 0 || map.height == 0) {
                            Toast.makeText(context, "El mapa todavía no está listo", Toast.LENGTH_SHORT).show()
                        } else {
                            sharingMap = true
                            scope.launch {
                                try { shareMapImage(context, map) } finally { sharingMap = false }
                            }
                        }
                    },
                    enabled = hasLocationPermission && !sharingMap
                ) {
                    Icon(
                        Icons.Default.Share, contentDescription = "Compartir mapa",
                        tint = if (hasLocationPermission && !sharingMap) TechGlowCyan else TextMuted
                    )
                }
            }

            // El error de mapa no muere en un catch silencioso: banner visible.
            mapError?.let { message ->
                Surface(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    shape = RoundedCornerShape(10.dp),
                    color = WarningAmber.copy(alpha = 0.9f)
                ) {
                    Text(
                        message, Modifier.padding(10.dp),
                        color = DeepSpaceTop, fontSize = 12.sp, fontWeight = FontWeight.W600
                    )
                }
                Spacer(Modifier.height(6.dp))
            }

            // B3: switches de capas: rastro del recorrido y puntos reportados.
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = DeepSpaceTop.copy(alpha = 0.8f)
                ) {
                    Row(
                        Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val switchColors = SwitchDefaults.colors(
                            checkedThumbColor = TechGlowCyan,
                            checkedTrackColor = TechGlowCyan.copy(alpha = 0.4f)
                        )
                        Text("Rastro", fontSize = 12.sp, color = TextSecondary)
                        Spacer(Modifier.width(8.dp))
                        Switch(
                            checked = showTrail,
                            onCheckedChange = { viewModel.toggleTrail() },
                            colors = switchColors
                        )
                        Spacer(Modifier.width(14.dp))
                        Text("Puntos", fontSize = 12.sp, color = TextSecondary)
                        Spacer(Modifier.width(8.dp))
                        Switch(
                            checked = showPoints,
                            onCheckedChange = { viewModel.togglePoints() },
                            colors = switchColors
                        )
                    }
                }
            }

            // Superficie OPACA obligatoria: SurfaceCard es blanco al 6 % de
            // alfa y sobre los tiles claros del mapa la lista queda invisible
            // (texto claro sobre fondo claro). DeepSpaceTop + borde para
            // despegarla del mapa + jerarquía nombre/detalle: legible al sol.
            AnimatedVisibility(visible = searchResults.isNotEmpty() && destination == null) {
                Card(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp).heightIn(max = 250.dp),
                    colors = CardDefaults.cardColors(containerColor = DeepSpaceTop),  // OPACO
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, TechGlowCyan.copy(alpha = 0.4f)),
                    elevation = CardDefaults.cardElevation(defaultElevation = 8.dp)
                ) {
                    LazyColumn(Modifier.fillMaxWidth()) {
                        items(searchResults) { result ->
                            // Nominatim devuelve una sola línea larga: el primer
                            // segmento es el nombre, el resto es el detalle.
                            val name = result.display_name.substringBefore(",")
                            val detail = result.display_name.substringAfter(",", "").trim()
                            Row(
                                Modifier.fillMaxWidth().clickable {
                                    viewModel.setDestination(result.lat.toDouble(), result.lon.toDouble())
                                }.padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.LocationOn, contentDescription = null, tint = TechGlowCyan, modifier = Modifier.size(20.dp))
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(name, fontSize = 14.sp, fontWeight = FontWeight.W600, color = TextPrimary, maxLines = 1)
                                    if (detail.isNotBlank()) {
                                        Text(detail, fontSize = 12.sp, color = TextSecondary, maxLines = 1)
                                    }
                                }
                            }
                            HorizontalDivider(thickness = 0.5.dp, color = SurfaceBorder)
                        }
                    }
                }
            }
        }
    }
}

/** B3: punto coloreado para marcar eventos/estados sobre el rastro. */
/** Punto reportado: chico, blanco con borde del trazo, para no competir con los eventos. */
private fun reportPointBitmap(): android.graphics.Bitmap {
    val bmp = android.graphics.Bitmap.createBitmap(18, 18, android.graphics.Bitmap.Config.ARGB_8888)
    android.graphics.Canvas(bmp).apply {
        drawCircle(9f, 9f, 6f, android.graphics.Paint().apply {
            color = android.graphics.Color.WHITE; isAntiAlias = true
            style = android.graphics.Paint.Style.FILL
        })
        drawCircle(9f, 9f, 6f, android.graphics.Paint().apply {
            color = DeepSpaceTop.toArgb(); isAntiAlias = true
            style = android.graphics.Paint.Style.STROKE; strokeWidth = 2.5f
        })
    }
    return bmp
}

private fun eventDotBitmap(colorInt: Int): android.graphics.Bitmap {
    val bmp = android.graphics.Bitmap.createBitmap(28, 28, android.graphics.Bitmap.Config.ARGB_8888)
    android.graphics.Canvas(bmp).apply {
        drawCircle(14f, 14f, 11f, android.graphics.Paint().apply {
            color = colorInt; isAntiAlias = true; style = android.graphics.Paint.Style.FILL
        })
        drawCircle(14f, 14f, 11f, android.graphics.Paint().apply {
            color = android.graphics.Color.WHITE; isAntiAlias = true
            style = android.graphics.Paint.Style.STROKE; strokeWidth = 3f
        })
    }
    return bmp
}

/**
 * Flecha de sentido del rastro. Dibujada apuntando al NORTE: el marcador la
 * rota al rumbo real del tramo. Cyan sobre el trazo Deep Space.
 */
private fun trailArrowBitmap(): android.graphics.Bitmap {
    val bmp = android.graphics.Bitmap.createBitmap(30, 30, android.graphics.Bitmap.Config.ARGB_8888)
    android.graphics.Canvas(bmp).apply {
        val path = android.graphics.Path().apply {
            moveTo(15f, 2f); lineTo(27f, 26f); lineTo(15f, 20f); lineTo(3f, 26f); close()
        }
        drawPath(path, android.graphics.Paint().apply {
            color = TechGlowCyan.toArgb(); isAntiAlias = true
            style = android.graphics.Paint.Style.FILL
        })
        drawPath(path, android.graphics.Paint().apply {
            color = DeepSpaceTop.toArgb(); isAntiAlias = true
            style = android.graphics.Paint.Style.STROKE; strokeWidth = 2f
        })
    }
    return bmp
}

/** Inicio del rastro: anillo blanco con centro verde — distinto de los puntos
 *  de evento (llenos) y del marcador de posición actual (gradiente). */
private fun trailStartBitmap(): android.graphics.Bitmap {
    val bmp = android.graphics.Bitmap.createBitmap(32, 32, android.graphics.Bitmap.Config.ARGB_8888)
    android.graphics.Canvas(bmp).apply {
        drawCircle(16f, 16f, 13f, android.graphics.Paint().apply {
            color = android.graphics.Color.WHITE; isAntiAlias = true
            style = android.graphics.Paint.Style.FILL
        })
        drawCircle(16f, 16f, 13f, android.graphics.Paint().apply {
            color = DeepSpaceTop.toArgb(); isAntiAlias = true
            style = android.graphics.Paint.Style.STROKE; strokeWidth = 3f
        })
        drawCircle(16f, 16f, 6f, android.graphics.Paint().apply {
            color = TechGlowGreen.toArgb(); isAntiAlias = true
            style = android.graphics.Paint.Style.FILL
        })
    }
    return bmp
}

/** Última posición registrada del rastro: disco cyan con borde blanco, más
 *  grande que los puntos de evento. Con el tracking vivo coincide con el
 *  marcador de posición del overlay — misma información, sin conflicto. */
private fun trailLastBitmap(): android.graphics.Bitmap {
    val bmp = android.graphics.Bitmap.createBitmap(36, 36, android.graphics.Bitmap.Config.ARGB_8888)
    android.graphics.Canvas(bmp).apply {
        drawCircle(18f, 18f, 14f, android.graphics.Paint().apply {
            color = TechGlowCyan.toArgb(); isAntiAlias = true
            style = android.graphics.Paint.Style.FILL
        })
        drawCircle(18f, 18f, 14f, android.graphics.Paint().apply {
            color = android.graphics.Color.WHITE; isAntiAlias = true
            style = android.graphics.Paint.Style.STROKE; strokeWidth = 4f
        })
    }
    return bmp
}

/**
 * Copia lo que se ve del mapa a una imagen PNG y abre WhatsApp (o WhatsApp
 * Business; sin ninguno, el selector del sistema) para mandarla. La imagen
 * queda en la caché de la app, se reemplaza en cada envío y se borra al
 * cerrar el recorrido o a las 24 h (IngestSender.purge).
 */
private suspend fun shareMapImage(context: android.content.Context, map: MapView) {
    // El dibujo de la vista tiene que correr en el hilo principal. Sin memoria
    // para la copia, se avisa: la app y el seguimiento siguen.
    val bitmap = try {
        android.graphics.Bitmap.createBitmap(map.width, map.height, android.graphics.Bitmap.Config.ARGB_8888)
            .also { map.draw(android.graphics.Canvas(it)) }
    } catch (_: OutOfMemoryError) {
        null
    } catch (_: RuntimeException) {
        null
    }
    if (bitmap == null) {
        Toast.makeText(context, "No se pudo armar la imagen del mapa", Toast.LENGTH_SHORT).show()
        return
    }
    val file = withContext(Dispatchers.IO) {
        runCatching {
            val dir = java.io.File(context.cacheDir, SHARED_DIR).apply { mkdirs() }
            java.io.File(dir, "mapa_recorrido.png").also { f ->
                f.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            }
        }.getOrNull()
    }
    bitmap.recycle()
    if (file == null) {
        Toast.makeText(context, "No se pudo armar la imagen del mapa", Toast.LENGTH_SHORT).show()
        return
    }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val caption = "Recorrido · " + java.time.LocalDateTime.now()
        .format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm"))
    val send = Intent(Intent.ACTION_SEND)
        .setType("image/png")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .putExtra(Intent.EXTRA_TEXT, caption)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    val opened = listOf("com.whatsapp", "com.whatsapp.w4b").any { pkg ->
        try {
            context.startActivity(Intent(send).setPackage(pkg)); true
        } catch (_: ActivityNotFoundException) { false }
    }
    if (!opened) {
        runCatching { context.startActivity(Intent.createChooser(send, "Compartir mapa")) }
    }
}

/** Carpeta de la caché para lo que se comparte (declarada en file_paths.xml). */
private const val SHARED_DIR = "shared"

/** Fecha/hora local del evento para el popup del mapa. */
private fun formatEventTime(timestamp: Long): String =
    java.time.Instant.ofEpochMilli(timestamp)
        .atZone(java.time.ZoneId.systemDefault())
        .format(java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy · HH:mm"))

