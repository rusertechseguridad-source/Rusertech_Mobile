package com.rusertech.mobile.ui.metrics

import com.rusertech.mobile.domain.model.EventType
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Qué ajuste del teléfono corrige una fila en rojo. */
enum class CheckFix { LOCATION_SETTINGS, APP_SETTINGS, BATTERY_SETTINGS, NETWORK_SETTINGS }

/** Una fila del semáforo: verde si [ok], rojo si no. [fix]: ajuste que la corrige. */
data class CheckRow(val label: String, val ok: Boolean, val text: String, val fix: CheckFix? = null)

/** Estado del seguimiento para el semáforo. */
data class TrackingStatus(
    val active: Boolean,
    /** Hora del último registro guardado (posición o latido); null = ninguno. */
    val lastRecordAt: Long?,
    /** Sin registros por más de esto, con el seguimiento activo, va en rojo. */
    val maxSilenceMs: Long
)

/**
 * Textos de la pantalla de métricas y del reporte para compartir. En un solo
 * lugar para que la pantalla y el reporte digan lo mismo.
 */
object MetricsReport {
    /** Sin un 200 en este tiempo y con algo pendiente, el envío se marca en rojo. */
    const val SERVER_STALE_MS = 5 * 60_000L

    /**
     * Tiempo con red, y con la pantalla abierta, antes de dar el envío por
     * fallido: al volver la señal, lo guardado tarda un momento en salir.
     */
    const val ONLINE_GRACE_MS = 2 * 60_000L

    fun checkRows(
        checks: PhoneChecks,
        tracking: TrackingStatus?,
        pending: PendingData?,
        lastSentAt: Long?,
        now: Long
    ): List<CheckRow> {
        val permissionText = when {
            !checks.locationPermission && checks.coarseOnly -> "Solo aproximada"
            !checks.locationPermission -> "No permitido"
            !checks.backgroundPermission -> "Solo con la app abierta"
            else -> "Permitido siempre"
        }
        val batteryText = if (checks.batteryPct < 0) "Sin dato"
            else "${checks.batteryPct} %" + if (checks.charging) " (cargando)" else ""
        return buildList {
            if (tracking != null) {
                add(CheckRow("Seguimiento", tracking.active, if (tracking.active) "Activo" else "Detenido"))
                val last = tracking.lastRecordAt
                if (tracking.active) {
                    val silent = last == null || now - last > tracking.maxSilenceMs
                    add(CheckRow(
                        "Último registro",
                        !silent,
                        if (last == null) "Ninguno todavía" else agoLabel(last, now)
                    ))
                }
            }
            add(CheckRow("GPS", checks.gpsOn, if (checks.gpsOn) "Encendido" else "Apagado", CheckFix.LOCATION_SETTINGS))
            add(CheckRow("Internet", checks.online, if (checks.online) "Conectado" else "Sin conexión", CheckFix.NETWORK_SETTINGS))
            add(CheckRow(
                "Permiso de ubicación",
                checks.locationPermission && checks.backgroundPermission,
                permissionText,
                CheckFix.APP_SETTINGS
            ))
            add(CheckRow("Batería", checks.charging || checks.batteryPct >= LOW_BATTERY_PCT, batteryText))
            add(CheckRow(
                "Ahorro de batería",
                checks.batteryUnrestricted,
                if (checks.batteryUnrestricted) "Sin restricciones" else "Restringida",
                CheckFix.BATTERY_SETTINGS
            ))
            add(CheckRow(
                "Notificaciones",
                checks.notifications,
                if (checks.notifications) "Permitidas" else "Bloqueadas",
                CheckFix.APP_SETTINGS
            ))
            add(CheckRow("Envío al servidor", serverOk(pending, checks, lastSentAt, now), serverText(lastSentAt, now)))
        }
    }

    /** Rojo solo con pendientes, red desde hace [ONLINE_GRACE_MS] y ningún 200 reciente. */
    fun serverOk(pending: PendingData?, checks: PhoneChecks?, lastSentAt: Long?, now: Long): Boolean {
        if ((pending?.total ?: 0) == 0) return true
        if (lastSentAt != null && now - lastSentAt < SERVER_STALE_MS) return true
        val onlineSince = checks?.onlineSince ?: return true
        return now - onlineSince < ONLINE_GRACE_MS
    }

    private fun serverText(lastSentAt: Long?, now: Long): String =
        if (lastSentAt == null) "Sin envíos todavía" else "Último envío ${timeLabel(lastSentAt, now)}"

    /** Texto junto al número de pendientes, según por qué no salieron. */
    fun pendingHint(pending: PendingData?, checks: PhoneChecks?, lastSentAt: Long?, now: Long): String = when {
        pending == null -> "Revisando…"
        pending.total == 0 -> "Todo enviado"
        checks?.online == false -> "Guardado en el teléfono. Se envía cuando haya señal"
        serverOk(pending, checks, lastSentAt, now) -> "Guardado en el teléfono. Se envía solo"
        else -> "Guardado, pero no se pudo enviar. Avisá al operador"
    }

    /** "26 km/h", o [empty] si no hay dato. */
    fun speedLabel(kmh: Int?, empty: String): String = kmh?.let { "$it km/h" } ?: empty

    /** Nombre del evento para mostrar ("Checkpoint", "Parada autorizada"...). */
    fun eventLabel(code: String): String = EventType.fromCode(code)?.displayName ?: code

    /** "1,2 MB", "350 KB". */
    fun bytesLabel(bytes: Long): String = when {
        bytes >= 1_048_576L -> String.format(LOCALE, "%.1f MB", bytes / 1_048_576.0)
        else -> "${(bytes + 1023) / 1024} KB"
    }

    /** "hace 3 min", "hace menos de 1 min". */
    fun agoLabel(at: Long, now: Long): String {
        val minutes = (now - at).coerceAtLeast(0) / 60_000L
        return when {
            minutes < 1 -> "hace menos de 1 min"
            minutes < 120 -> "hace $minutes min"
            else -> timeLabel(at, now)
        }
    }

    /** "20:15" si es de hoy; "14/12 20:15" si no. */
    fun timeLabel(at: Long, now: Long): String {
        val a = Calendar.getInstance().apply { timeInMillis = at }
        val n = Calendar.getInstance().apply { timeInMillis = now }
        val sameDay = a.get(Calendar.YEAR) == n.get(Calendar.YEAR) &&
            a.get(Calendar.DAY_OF_YEAR) == n.get(Calendar.DAY_OF_YEAR)
        val pattern = if (sameDay) "HH:mm" else "dd/MM HH:mm"
        return SimpleDateFormat(pattern, LOCALE).format(Date(at))
    }

    /** Reporte en texto para WhatsApp o para guardar en el teléfono. */
    fun buildText(
        appName: String,
        now: Long,
        plate: String,
        metrics: TripMetrics?,
        pending: PendingData?,
        dataUsage: Pair<Long, Long>,
        rows: List<CheckRow>
    ): String = buildString {
        appendLine("$appName · Métricas y verificaciones")
        appendLine(SimpleDateFormat("dd/MM/yyyy HH:mm", LOCALE).format(Date(now)))
        if (plate.isNotBlank()) appendLine("Patente: $plate")
        appendLine()
        appendLine("RECORRIDO")
        if (metrics == null) {
            appendLine("Sin recorrido en curso")
        } else {
            appendLine("Velocidad promedio en movimiento: ${speedLabel(metrics.averageSpeedKmh, "sin datos")}")
            appendLine("Velocidad máxima: ${speedLabel(metrics.maxSpeedKmh, "sin datos")}")
            appendLine("Velocidad mínima en movimiento: ${speedLabel(metrics.minSpeedKmh, "sin datos")}")
            appendLine("Puntos registrados: ${metrics.points}")
            if (metrics.events.isEmpty()) appendLine("Eventos: ninguno")
            else {
                appendLine("Eventos: ${metrics.events.sumOf { it.count }}")
                metrics.events.forEach { appendLine("  · ${eventLabel(it.type)}: ${it.count}") }
            }
        }
        appendLine()
        appendLine("ESTADO DEL TELÉFONO")
        rows.forEach { appendLine("${if (it.ok) "🟢" else "🔴"} ${it.label}: ${it.text}") }
        appendLine()
        if (pending == null) {
            appendLine("PENDIENTE DE ENVÍO: sin dato")
        } else {
            appendLine("PENDIENTE DE ENVÍO: ${pending.total}")
            if (pending.total > 0) {
                appendLine("  · Posiciones: ${pending.points}")
                appendLine("  · Eventos: ${pending.events}")
                appendLine("  · Fotos: ${pending.photos}")
            }
        }
        appendLine()
        appendLine("DATOS USADOS")
        if (metrics != null) appendLine("Este recorrido: ${bytesLabel(dataUsage.second)}")
        append("Total de la app: ${bytesLabel(dataUsage.first)}")
    }

    private const val LOW_BATTERY_PCT = 20
    private val LOCALE = Locale("es", "AR")
}
