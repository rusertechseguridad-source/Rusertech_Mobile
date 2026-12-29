package com.rusertech.mobile.ui.common

import android.text.format.DateUtils
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.rusertech.mobile.R
import com.rusertech.mobile.ui.theme.TextPrimary
import com.rusertech.mobile.ui.theme.WarningAmber
import com.rusertech.mobile.util.BackgroundNotice
import com.rusertech.mobile.util.OemUtil
import com.rusertech.mobile.util.RebootCut
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Permiso de autoencendido, releído cada vez que la pantalla vuelve al frente. Ver [OemUtil.autostartAllowed]. */
@Composable
fun rememberAutostartAllowed(): Boolean? {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var allowed by remember { mutableStateOf(OemUtil.autostartAllowed(context)) }
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) allowed = OemUtil.autostartAllowed(context)
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    return allowed
}

/**
 * Aviso ámbar con el paso a seguir; tocarlo abre el ajuste que corresponde.
 * [onDismiss] agrega "Entendido" en los avisos de algo que ya pasó.
 */
@Composable
fun BackgroundNoticeBanner(
    notice: BackgroundNotice, autostart: Boolean?, cut: RebootCut?, onDismiss: (() -> Unit)?
) {
    val context = LocalContext.current
    val xiaomi = remember { OemUtil.isXiaomi() }
    val what = when (notice) {
        BackgroundNotice.UNSENT -> stringResource(R.string.notice_unsent)
        BackgroundNotice.REBOOT_CUT, BackgroundNotice.REBOOT_LOCKED -> cutText(cut)
        BackgroundNotice.LATE -> stringResource(R.string.notice_late)
        BackgroundNotice.AUTOSTART_OFF -> stringResource(R.string.notice_autostart_off)
    }
    val step = when {
        notice == BackgroundNotice.REBOOT_LOCKED -> stringResource(R.string.notice_step_unlock)
        autostart == false -> stringResource(R.string.notice_step_autostart, stringResource(R.string.app_name))
        // Ya dio el permiso de Xiaomi: se reconoce, y falta el otro ajuste.
        autostart == true -> stringResource(R.string.notice_step_battery_left)
        // Xiaomi que no deja leer el permiso: puede no tener esa lista.
        xiaomi || notice == BackgroundNotice.REBOOT_CUT -> stringResource(R.string.notice_step_start_alone)
        else -> stringResource(R.string.notice_step_battery)
    }
    val modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)
    val shape = RoundedCornerShape(10.dp)
    val background = WarningAmber.copy(alpha = 0.15f)
    val border = BorderStroke(1.dp, WarningAmber)
    val content = @Composable {
        Column(Modifier.padding(12.dp)) {
            Text(what, color = TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.W600)
            Text(step, Modifier.padding(top = 4.dp), color = TextPrimary, fontSize = 15.sp)
            if (onDismiss != null) {
                TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End).heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.late_banner_dismiss), color = TextPrimary, fontSize = 14.sp)
                }
            }
        }
    }
    if (notice == BackgroundNotice.REBOOT_LOCKED) {
        // No depende de un ajuste: no es un botón.
        Surface(modifier = modifier, shape = shape, color = background, border = border, content = content)
    } else {
        Surface(
            onClick = {
                if (xiaomi && autostart != true) OemUtil.openAutostartSettings(context) else OemUtil.openAppSettings(context)
            },
            modifier = modifier, shape = shape, color = background, border = border, content = content
        )
    }
}

/** El tramo cortado. Lo que no es de hoy lleva la fecha: el aviso dura 24 h. */
@Composable
private fun cutText(cut: RebootCut?): String {
    val from = cut?.from ?: return stringResource(R.string.notice_reboot_cut_unknown)
    return stringResource(R.string.notice_reboot_cut, hourOrDate(from), hourOrDate(cut.to))
}

private fun hourOrDate(at: Long): String =
    SimpleDateFormat(if (DateUtils.isToday(at)) "HH:mm" else "dd/MM HH:mm", Locale.getDefault()).format(Date(at))
