package com.rusertech.mobile.ui.metrics

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rusertech.mobile.R
import com.rusertech.mobile.util.BatteryOptimizationUtil
import com.rusertech.mobile.ui.theme.SOSRed
import com.rusertech.mobile.ui.theme.SuccessGreen
import com.rusertech.mobile.ui.theme.SurfaceBorder
import com.rusertech.mobile.ui.theme.SurfaceCard
import com.rusertech.mobile.ui.theme.TextPrimary
import com.rusertech.mobile.ui.theme.TextSecondary
import com.rusertech.mobile.ui.theme.WarningAmber
import com.rusertech.mobile.ui.theme.deepSpaceGradient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Métricas & Verificaciones: resumen del recorrido, semáforo del teléfono,
 * lo pendiente de envío y los datos usados. Se puede compartir por WhatsApp
 * o guardar como texto en el teléfono.
 */
@Composable
fun MetricsScreen(onBack: () -> Unit, viewModel: MetricsViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val metrics by viewModel.metrics.collectAsStateWithLifecycle()
    val pending by viewModel.pending.collectAsStateWithLifecycle()
    val checks by viewModel.checks.collectAsStateWithLifecycle()
    val lastSentAt by viewModel.lastSentAt.collectAsStateWithLifecycle()
    val dataUsage by viewModel.dataUsage.collectAsStateWithLifecycle()
    val plate by viewModel.plate.collectAsStateWithLifecycle()
    val tracking by viewModel.tracking.collectAsStateWithLifecycle()
    val appName = stringResource(R.string.app_name)

    // Reloj propio: si el seguimiento se corta no cambia ningún dato, y el
    // semáforo tiene que pasar a rojo igual.
    var clock by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            clock = System.currentTimeMillis()
            delay(3_000)
        }
    }

    fun reportText(): String {
        val now = System.currentTimeMillis()
        val rows = checks?.let { MetricsReport.checkRows(it, tracking, pending, lastSentAt, now) }.orEmpty()
        return MetricsReport.buildText(appName, now, plate, metrics, pending, dataUsage, rows)
    }

    // Guardar: el sistema pregunta dónde (Descargas por defecto); no pide permisos.
    val saveLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = reportText()
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) } != null
                }.getOrDefault(false)
            }
            Toast.makeText(context, if (ok) "Guardado en el teléfono" else "No se pudo guardar", Toast.LENGTH_SHORT).show()
        }
    }

    Column(
        Modifier.fillMaxSize().background(deepSpaceGradient()).systemBarsPadding()
            .verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Volver", tint = TextPrimary)
            }
            Text("Métricas & Verificaciones", fontSize = 20.sp, fontWeight = FontWeight.W500, color = TextPrimary)
        }

        // Lo pendiente, arriba: es lo que más importa mirar.
        val total = pending?.total ?: 0
        Section("Pendiente de envío") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (pending == null) "–" else "$total", fontSize = 40.sp, fontWeight = FontWeight.W600,
                    color = when {
                        pending == null -> TextSecondary
                        total == 0 -> SuccessGreen
                        else -> WarningAmber
                    }
                )
                Spacer(Modifier.width(14.dp))
                Text(
                    MetricsReport.pendingHint(pending, checks, lastSentAt, clock),
                    color = TextPrimary, fontSize = 15.sp
                )
            }
            if (total > 0) {
                pending?.let {
                    Line("Posiciones", "${it.points}")
                    Line("Eventos", "${it.events}")
                    Line("Fotos", "${it.photos}")
                }
            }
        }

        Section("Estado del teléfono") {
            val c = checks
            if (c == null) {
                Text("Revisando…", color = TextSecondary, fontSize = 14.sp)
            } else {
                MetricsReport.checkRows(c, tracking, pending, lastSentAt, clock).forEach { row ->
                    // Una fila en rojo que se puede corregir lleva al ajuste del teléfono.
                    val fix = row.fix.takeIf { !row.ok }
                    Column(
                        Modifier.fillMaxWidth()
                            .then(
                                if (fix != null) Modifier.clickable { openFix(context, fix) }.heightIn(min = 48.dp)
                                else Modifier
                            )
                            .padding(vertical = 4.dp)
                    ) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(14.dp).background(if (row.ok) SuccessGreen else SOSRed, CircleShape))
                            Spacer(Modifier.width(10.dp))
                            Text(row.label, color = TextPrimary, fontSize = 15.sp, modifier = Modifier.weight(1f))
                            Text(
                                row.text, color = if (row.ok) TextSecondary else TextPrimary,
                                fontSize = 14.sp, fontWeight = if (row.ok) FontWeight.Normal else FontWeight.W600,
                                textAlign = TextAlign.End, modifier = Modifier.widthIn(max = 170.dp)
                            )
                        }
                        if (fix != null) {
                            Text(
                                "Tocá para corregir", color = WarningAmber, fontSize = 13.sp,
                                modifier = Modifier.padding(start = 24.dp, top = 2.dp)
                            )
                        }
                    }
                }
            }
        }

        Section("Recorrido") {
            val m = metrics
            if (m == null) {
                Text(if (checks == null) "Revisando…" else "Sin recorrido en curso", color = TextSecondary, fontSize = 15.sp)
            } else {
                Line("Velocidad promedio en movimiento", MetricsReport.speedLabel(m.averageSpeedKmh, "Sin datos"))
                Line("Velocidad máxima", MetricsReport.speedLabel(m.maxSpeedKmh, "Sin datos"))
                Line("Velocidad mínima en movimiento", MetricsReport.speedLabel(m.minSpeedKmh, "Sin datos"))
                Line("Puntos registrados", "${m.points}")
                if (m.events.isEmpty()) {
                    Line("Eventos", "Ninguno")
                } else {
                    // El detalle por tipo se despliega a pedido: cerrado, la
                    // pantalla no se alarga con cada tipo de evento.
                    var expanded by rememberSaveable { mutableStateOf(false) }
                    Row(
                        Modifier.fillMaxWidth().clickable { expanded = !expanded }.heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Eventos", color = TextPrimary, fontSize = 15.sp, modifier = Modifier.weight(1f))
                        Text("${m.events.sumOf { it.count }}", color = TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.W500)
                        Icon(
                            if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            if (expanded) "Ocultar detalle" else "Ver detalle",
                            tint = TextSecondary, modifier = Modifier.padding(start = 6.dp).size(22.dp)
                        )
                    }
                    if (expanded) {
                        m.events.forEach { Line("   ${MetricsReport.eventLabel(it.type)}", "${it.count}", muted = true) }
                    }
                }
            }
        }

        Section("Datos usados") {
            if (metrics != null) Line("Este recorrido", MetricsReport.bytesLabel(dataUsage.second))
            Line("Total de la app", MetricsReport.bytesLabel(dataUsage.first))
        }

        OutlinedButton(
            onClick = {
                val text = reportText()
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                // WhatsApp, después WhatsApp Business; sin ninguno, el selector
                // del sistema (correo, Telegram, etc.).
                val opened = WHATSAPP_PACKAGES.any { pkg ->
                    try {
                        context.startActivity(Intent(send).setPackage(pkg)); true
                    } catch (_: ActivityNotFoundException) { false }
                }
                if (!opened) {
                    runCatching { context.startActivity(Intent.createChooser(send, "Compartir métricas")) }
                }
            },
            modifier = Modifier.fillMaxWidth().height(52.dp),
            shape = RoundedCornerShape(12.dp), border = BorderStroke(0.5.dp, SuccessGreen.copy(alpha = 0.6f)),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = SuccessGreen)
        ) {
            Icon(Icons.Default.Share, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
            Text("Compartir por WhatsApp", fontSize = 15.sp)
        }
        OutlinedButton(
            onClick = {
                val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
                try {
                    saveLauncher.launch("metricas_$stamp.txt")
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(context, "No se pudo abrir el selector de archivos", Toast.LENGTH_SHORT).show()
                }
            },
            modifier = Modifier.fillMaxWidth().height(52.dp),
            shape = RoundedCornerShape(12.dp), border = BorderStroke(0.5.dp, SurfaceBorder),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = TextPrimary)
        ) {
            Icon(Icons.Default.Download, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp))
            Text("Guardar en el teléfono", fontSize = 15.sp)
        }
        Spacer(Modifier.height(8.dp))
    }
}

private val WHATSAPP_PACKAGES = listOf("com.whatsapp", "com.whatsapp.w4b")

/** Abre el ajuste del teléfono que corrige una fila en rojo. */
private fun openFix(context: android.content.Context, fix: CheckFix) {
    when (fix) {
        CheckFix.BATTERY_SETTINGS -> BatteryOptimizationUtil.openBatteryOptimizationSettings(context)
        CheckFix.LOCATION_SETTINGS -> runCatching {
            context.startActivity(
                Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
        CheckFix.NETWORK_SETTINGS -> runCatching {
            context.startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        CheckFix.APP_SETTINGS -> runCatching {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = SurfaceCard),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(0.5.dp, SurfaceBorder)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title.uppercase(), color = TextSecondary, fontSize = 13.sp, fontWeight = FontWeight.W600)
            content()
        }
    }
}

@Composable
private fun Line(label: String, value: String, muted: Boolean = false) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(label, color = if (muted) TextSecondary else TextPrimary, fontSize = 15.sp, modifier = Modifier.weight(1f))
        Text(value, color = if (muted) TextSecondary else TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.W500)
    }
}
