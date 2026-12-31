package com.rusertech.mobile.ui.trips

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.rusertech.mobile.BuildConfig
import com.rusertech.mobile.R
import com.rusertech.mobile.data.remote.api.PendingTrip
import com.rusertech.mobile.data.repository.EventRepository
import com.rusertech.mobile.data.repository.SosRepository
import com.rusertech.mobile.ui.common.BackgroundNoticeBanner
import com.rusertech.mobile.ui.common.DriverBadge
import com.rusertech.mobile.ui.common.GradientButton
import com.rusertech.mobile.ui.common.SosHoldButton
import com.rusertech.mobile.ui.common.contactOperator
import com.rusertech.mobile.ui.common.rememberAutostartAllowed
import com.rusertech.mobile.ui.common.sosButtonText
import com.rusertech.mobile.ui.common.sosHintIsWarning
import com.rusertech.mobile.ui.theme.*
import com.rusertech.mobile.ui.trips.TripsViewModel.Problem
import com.rusertech.mobile.util.BackgroundNotice
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Bandeja de viajes: el autorizado, con su botón; los demás, en gris. */
@Composable
fun TripsScreen(onStarted: () -> Unit, viewModel: TripsViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val driverName by viewModel.driverName.collectAsStateWithLifecycle()
    val photoAt by viewModel.driverPhotoAt.collectAsStateWithLifecycle()
    val operatorPhone = stringResource(R.string.operator_contact_phone)
    val help = stringResource(R.string.trips_whatsapp, stringResource(R.string.app_name_branded))

    val openTrip by viewModel.hasOpenTrip.collectAsStateWithLifecycle(initialValue = false)
    LaunchedEffect(openTrip) { if (openTrip) onStarted() }
    var confirming by remember { mutableStateOf<PendingTrip?>(null) }

    // Solo con la pantalla a la vista: así aparece solo cuando lo autorizan.
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            viewModel.retryQueuedSos()
            while (true) {
                viewModel.refresh()
                delay(TripsViewModel.REFRESH_MS)
            }
        }
    }

    Column(Modifier.fillMaxSize().background(deepSpaceGradient()).systemBarsPadding().padding(20.dp)) {
        DriverBadge(driverName, photoAt)
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
            Spacer(Modifier.height(12.dp))
            // Se pide acá, antes del primer viaje: es cuando se instala el teléfono.
            val autostart = rememberAutostartAllowed()
            if (autostart == false) {
                BackgroundNoticeBanner(BackgroundNotice.AUTOSTART_OFF, autostart, cut = null, onDismiss = null)
                Spacer(Modifier.height(12.dp))
            }
            Text(stringResource(R.string.trips_title), fontSize = 24.sp, fontWeight = FontWeight.W600, color = TextPrimary)
            Spacer(Modifier.height(12.dp))
            if (viewModel.pendingClose) Notice(stringResource(R.string.trips_pending_close))
            if (viewModel.locationOff) Notice(stringResource(R.string.trips_location_off))
            // Uno solo: sin conexión, el aviso general; si no, el del inicio fallido.
            val startError = viewModel.startError?.takeIf { viewModel.problem != Problem.OFFLINE }
            viewModel.problem?.takeIf { startError == null }?.let {
                Notice(stringResource(when (it) {
                    Problem.OFFLINE -> R.string.trips_offline
                    Problem.UNAVAILABLE -> R.string.trips_unavailable
                    Problem.NOT_RECOGNIZED -> R.string.trips_not_recognized
                }))
            }

            val trips = viewModel.trips
            if (viewModel.problem != null && !trips.isNullOrEmpty()) viewModel.readAt?.let {
                Text(stringResource(R.string.trips_read_at, timeLabel(it)), fontSize = 14.sp, color = TextSecondary)
                Spacer(Modifier.height(12.dp))
            }
            when {
                trips == null && viewModel.problem == null -> Hint(stringResource(R.string.trips_loading))
                trips != null && trips.isEmpty() && viewModel.problem == null -> Hint(stringResource(R.string.trips_empty))
                trips != null -> trips.forEach { trip ->
                    TripCard(
                        trip,
                        canStart = viewModel.starting == null && viewModel.problem != Problem.OFFLINE,
                        starting = viewModel.starting == trip.id,
                        error = startError?.takeIf { it.first == trip.id }?.second
                    ) { confirming = trip }
                    Spacer(Modifier.height(12.dp))
                }
            }
            // El viaje que falló puede no estar más en la lista.
            startError?.takeIf { e -> trips?.none { it.id == e.first } != false }?.let { Notice(it.second) }

            if (operatorPhone.isNotBlank()) {
                TextButton(
                    onClick = { contactOperator(context, operatorPhone, help) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) { Text(stringResource(R.string.trips_contact), fontSize = 14.sp, color = TechGlowCyan) }
            }
            if (viewModel.canStartTest) {
                TextButton(
                    onClick = viewModel::startTest,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                ) { Text(stringResource(R.string.trips_test), fontSize = 13.sp, color = WarningAmber) }
            }
            Text(
                stringResource(R.string.app_version_label, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
                fontSize = 12.sp, color = TextSecondary, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()
            )
        }

        Spacer(Modifier.height(8.dp))
        // Siempre a la vista: el pánico no depende de tener un viaje abierto.
        Row(Modifier.fillMaxWidth().height(64.dp), Arrangement.spacedBy(12.dp)) {
            val withoutPosition by viewModel.sosWithoutPosition.collectAsStateWithLifecycle()
            val shownSos = viewModel.sosResult ?: when (withoutPosition) {
                EventRepository.SosWithoutPosition.UNSENT -> SosRepository.Result.QUEUED_NO_POSITION
                EventRepository.SosWithoutPosition.SENT -> SosRepository.Result.SENT_NO_POSITION
                null -> null
            }
            val (sosLabel, sosHint) = sosButtonText(
                shownSos, stringResource(R.string.sos_short), stringResource(R.string.sos_hold_short)
            )
            SosHoldButton(
                label = sosLabel, hint = sosHint, onTrigger = viewModel::fireSos,
                modifier = Modifier.width(116.dp).fillMaxHeight(),
                labelSize = if (shownSos == null) 20.sp else 18.sp,
                hintWarning = sosHintIsWarning(shownSos)
            )
            OutlinedButton(
                onClick = viewModel::refreshNow,
                enabled = !viewModel.isLoading && viewModel.starting == null,
                modifier = Modifier.weight(1f).fillMaxHeight(),
                border = BorderStroke(1.dp, TechGlowCyan),
                shape = RoundedCornerShape(14.dp)
            ) {
                Text(
                    stringResource(if (viewModel.isLoading) R.string.trips_refreshing else R.string.trips_refresh),
                    fontSize = 15.sp, color = TechGlowCyan
                )
            }
        }
    }

    // Iniciar no tiene vuelta atrás sin el operador: un roce no alcanza.
    confirming?.let { trip ->
        AlertDialog(
            onDismissRequest = { confirming = null },
            title = { Text(tripTitle(trip), color = TextPrimary) },
            text = { Text(stringResource(R.string.trips_confirm), color = TextSecondary) },
            confirmButton = {
                TextButton(onClick = { confirming = null; viewModel.start(trip) }) {
                    Text(stringResource(R.string.trips_confirm_yes), color = TechGlowCyan, fontWeight = FontWeight.W600)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirming = null }) {
                    Text(stringResource(R.string.trips_confirm_no), color = TextPrimary)
                }
            },
            containerColor = DeepSpaceTop
        )
    }
}

@Composable
private fun TripCard(trip: PendingTrip, canStart: Boolean, starting: Boolean, error: String?, onStart: () -> Unit) {
    val main = if (trip.enabled) TextPrimary else TextSecondary
    Column(
        Modifier.fillMaxWidth()
            .background(if (trip.enabled) SurfaceElevated else SurfaceCard, RoundedCornerShape(14.dp))
            .padding(16.dp)
    ) {
        Text(
            stringResource(if (trip.enabled) R.string.trips_ready else R.string.trips_waiting),
            fontSize = 13.sp, fontWeight = FontWeight.W600, color = if (trip.enabled) TechGlowCyan else TextSecondary
        )
        Spacer(Modifier.height(6.dp))
        Text(tripTitle(trip), fontSize = 18.sp, fontWeight = FontWeight.W600, color = main)
        val detail = listOfNotNull(
            trip.scheduledAt?.let { stringResource(R.string.trips_departure, departureLabel(it)) },
            trip.plate.takeIf { it.isNotBlank() }?.let { stringResource(R.string.trips_plate, it) }
        )
        if (detail.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text(detail.joinToString(" · "), fontSize = 14.sp, color = main)
        }
        if (trip.enabled) {
            Spacer(Modifier.height(14.dp))
            GradientButton(
                stringResource(if (trip.isFree) R.string.trips_start_free else R.string.trips_start),
                canStart, starting, onStart
            )
        }
        // También en gris: pudieron retirarle la autorización justo al tocar.
        error?.let {
            Spacer(Modifier.height(10.dp))
            Text(it, fontSize = 14.sp, color = WarningAmber)
        }
    }
}

@Composable
private fun tripTitle(trip: PendingTrip): String = when {
    trip.isFree -> stringResource(R.string.trips_free)
    trip.origin.isNotBlank() && trip.destination.isNotBlank() -> "${trip.origin} → ${trip.destination}"
    trip.destination.isNotBlank() -> trip.destination
    trip.origin.isNotBlank() -> trip.origin
    else -> stringResource(R.string.trips_number, trip.id)
}

/** "05/01 08:00", en la hora del teléfono. */
private fun departureLabel(at: Long): String = SimpleDateFormat("dd/MM HH:mm", Locale("es", "AR")).format(Date(at))

private fun timeLabel(at: Long): String = SimpleDateFormat("HH:mm", Locale("es", "AR")).format(Date(at))

@Composable
private fun Notice(text: String) {
    Text(text, fontSize = 14.sp, color = WarningAmber)
    Spacer(Modifier.height(12.dp))
}

@Composable
private fun Hint(text: String) {
    Box(Modifier.fillMaxWidth().padding(vertical = 40.dp), contentAlignment = Alignment.Center) {
        Text(text, fontSize = 16.sp, color = TextSecondary, textAlign = TextAlign.Center)
    }
}
