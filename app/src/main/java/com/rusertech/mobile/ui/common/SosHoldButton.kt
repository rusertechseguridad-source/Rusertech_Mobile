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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rusertech.mobile.R
import com.rusertech.mobile.ui.theme.SOSVivid
import kotlinx.coroutines.delay

/** Tiempo que hay que mantener presionado el botón de pánico para dispararlo. */
const val SOS_HOLD_MS = 1_000L

/**
 * Botón de pánico de mantener presionado (I8). Un toque corto no hace nada:
 * hay que sostenerlo [SOS_HOLD_MS] mientras el relleno avanza, así un roce en
 * el bolsillo no dispara un SOS (cada uno genera emails reales). Soltar antes
 * cancela.
 *
 * @param label texto principal; [hint] va debajo, más chico. Si [hint] es null
 *   solo se muestra [label] (por ejemplo, la confirmación "Enviado").
 */
@Composable
fun SosHoldButton(
    label: String,
    hint: String?,
    onTrigger: () -> Unit,
    modifier: Modifier = Modifier,
    labelSize: TextUnit = 20.sp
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
            .background(SOSVivid.copy(alpha = 0.6f))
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
        // Relleno progresivo: el conductor ve que el disparo está en curso.
        Box(Modifier.fillMaxWidth(progress).fillMaxHeight().background(SOSVivid))
        Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(label, fontSize = labelSize, fontWeight = FontWeight.Bold, color = Color.White)
            if (hint != null) {
                Text(hint, fontSize = 11.sp, color = Color.White.copy(alpha = 0.85f))
            }
        }
    }
}
