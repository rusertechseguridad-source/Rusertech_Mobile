package com.rusertech.mobile.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rusertech.mobile.R
import com.rusertech.mobile.data.repository.SosRepository
import com.rusertech.mobile.ui.theme.SOSVivid
import kotlinx.coroutines.delay

/** Tiempo que hay que mantener presionado el botón de pánico para dispararlo. */
const val SOS_HOLD_MS = 1_000L

/** Escala de fuente máxima del texto dentro del botón de pánico. */
private const val SOS_MAX_FONT_SCALE = 1.3f

/**
 * true si el texto chico del botón es una advertencia que el conductor tiene
 * que notar: el SOS tiene una posición vieja o no tiene ubicación.
 */
fun sosHintIsWarning(result: SosRepository.Result?): Boolean =
    result == SosRepository.Result.SAVED_STALE || result == SosRepository.Result.QUEUED_NO_POSITION ||
        result == SosRepository.Result.SENT_NO_POSITION

/**
 * Texto principal y secundario del botón de pánico según el resultado del
 * último disparo. Con [result] null muestra el texto de reposo de cada
 * pantalla ([idleLabel] / [idleHint]).
 */
@Composable
fun sosButtonText(result: SosRepository.Result?, idleLabel: String, idleHint: String): Pair<String, String?> =
    when (result) {
        SosRepository.Result.SAVED ->
            stringResource(R.string.sos_saved_short) to stringResource(R.string.sos_sending_hint)
        SosRepository.Result.SAVED_OFFLINE ->
            stringResource(R.string.sos_saved_short) to stringResource(R.string.sos_saved_hint)
        SosRepository.Result.SAVED_STALE ->
            stringResource(R.string.sos_saved_short) to stringResource(R.string.sos_stale_hint)
        SosRepository.Result.QUEUED_NO_POSITION ->
            stringResource(R.string.sos_queued_short) to stringResource(R.string.sos_queued_hint)
        SosRepository.Result.SENT_NO_POSITION ->
            stringResource(R.string.sos_sent_short) to stringResource(R.string.sos_queued_hint)
        SosRepository.Result.FAILED ->
            stringResource(R.string.sos_failed_short) to stringResource(R.string.sos_failed_hint)
        SosRepository.Result.NO_IDENTITY, null -> idleLabel to idleHint
    }

/** Cuánto queda visible la confirmación: lo que no salió todavía, más tiempo. */
fun sosFeedbackMs(result: SosRepository.Result): Long =
    if (result == SosRepository.Result.SAVED) 3_000L else 8_000L

/**
 * Botón de pánico de mantener presionado (I8). Un toque corto no hace nada:
 * hay que sostenerlo [SOS_HOLD_MS] mientras el relleno avanza, así un roce en
 * el bolsillo no dispara un SOS (cada uno genera emails reales). Soltar antes
 * cancela.
 *
 * @param label texto principal; [hint] va debajo, más chico. Si [hint] es null
 *   solo se muestra [label]. La confirmación nunca dice "Enviado": el SOS
 *   se confirma guardado ("Guardado"), el envío no depende del teléfono.
 */
@Composable
fun SosHoldButton(
    label: String,
    hint: String?,
    onTrigger: () -> Unit,
    modifier: Modifier = Modifier,
    labelSize: TextUnit = 20.sp,
    hintWarning: Boolean = false
) {
    // El lambda puede cambiar entre recomposiciones (modo silencioso): se
    // dispara siempre la versión vigente.
    val currentOnTrigger by rememberUpdatedState(onTrigger)
    val a11yLabel = stringResource(R.string.sos_a11y)
    var pressing by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(pressing) {
        if (pressing) {
            val steps = 20
            repeat(steps) {
                delay(SOS_HOLD_MS / steps)
                progress = (it + 1) / steps.toFloat()
            }
            currentOnTrigger()
            pressing = false
        }
        progress = 0f
    }
    Box(
        modifier
            .clip(RoundedCornerShape(14.dp))
            .background(SOSVivid)
            .semantics { contentDescription = a11yLabel }
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        pressing = true
                        tryAwaitRelease()
                        pressing = false
                    }
                )
            }
    ) {
        // Relleno progresivo claro sobre el rojo pleno: el conductor ve que el
        // disparo está en curso.
        Box(Modifier.fillMaxWidth(progress).fillMaxHeight().background(Color.White.copy(alpha = 0.35f)))
        // El botón tiene alto fijo: con la fuente del sistema muy grande, el
        // texto de la confirmación se cortaría. La escala se limita a
        // SOS_MAX_FONT_SCALE solo dentro del botón.
        val density = LocalDensity.current
        CompositionLocalProvider(
            LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(SOS_MAX_FONT_SCALE))
        ) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                // Una sola línea cada uno: con la fuente grande, una palabra
                // partida empujaría la advertencia fuera del botón.
                Text(
                    label, fontSize = labelSize, fontWeight = FontWeight.Bold, color = Color.White,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                if (hint != null) {
                    // Una advertencia (posición vieja, en cola sin GPS) se lee de
                    // un vistazo: blanco pleno, en negrita y un punto más grande.
                    if (hintWarning) {
                        Text(
                            hint, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color.White,
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                    } else {
                        Text(
                            hint, fontSize = 11.sp, color = Color.White.copy(alpha = 0.85f),
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}
