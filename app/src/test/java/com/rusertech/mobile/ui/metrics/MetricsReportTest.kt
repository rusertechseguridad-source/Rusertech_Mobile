package com.rusertech.mobile.ui.metrics

import com.rusertech.mobile.data.local.db.TypeCount
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MetricsReportTest {
    private val allOk = PhoneChecks(
        gpsOn = true, online = true, locationPermission = true, coarseOnly = true, backgroundPermission = true,
        batteryPct = 80, charging = false, batteryUnrestricted = true, notifications = true
    )

    @Test
    fun `todo bien da todo en verde`() {
        val rows = MetricsReport.checkRows(allOk, null, PendingData(0, 0, 0), null, 0L)
        assertTrue(rows.all { it.ok })
        assertEquals("Encendido", rows.first { it.label == "GPS" }.text)
    }

    @Test
    fun `gps apagado y permiso solo en primer plano en rojo`() {
        val rows = MetricsReport.checkRows(
            allOk.copy(gpsOn = false, backgroundPermission = false), null, PendingData(0, 0, 0), null, 0L
        )
        assertFalse(rows.first { it.label == "GPS" }.ok)
        assertEquals("Apagado", rows.first { it.label == "GPS" }.text)
        assertEquals("Solo con la app abierta", rows.first { it.label == "Permiso de ubicación" }.text)
    }

    @Test
    fun `envio en rojo con pendientes y sin 200 reciente`() {
        val now = 10 * 60_000L
        val stale = MetricsReport.checkRows(allOk.copy(onlineSince = 0L), null, PendingData(3, 0, 0), 0L, now)
        assertFalse(stale.first { it.label == "Envío al servidor" }.ok)
        val fresh = MetricsReport.checkRows(allOk, null, PendingData(3, 0, 0), now - 60_000L, now)
        assertTrue(fresh.first { it.label == "Envío al servidor" }.ok)
        // Recién volvió la señal: todavía no es una falla.
        val back = MetricsReport.checkRows(allOk.copy(onlineSince = now - 10_000L), null, PendingData(3, 0, 0), 0L, now)
        assertTrue(back.first { it.label == "Envío al servidor" }.ok)
    }

    @Test
    fun `bateria baja en rojo salvo cargando`() {
        assertFalse(MetricsReport.checkRows(allOk.copy(batteryPct = 10), null, null, null, 0L).first { it.label == "Batería" }.ok)
        assertTrue(MetricsReport.checkRows(allOk.copy(batteryPct = 10, charging = true), null, null, null, 0L).first { it.label == "Batería" }.ok)
    }

    @Test
    fun `el reporte lleva recorrido, semaforo, pendientes y datos`() {
        val rows = MetricsReport.checkRows(allOk, null, PendingData(2, 1, 0), null, 0L)
        val text = MetricsReport.buildText(
            "App", 0L, "FFT540",
            TripMetrics(averageSpeedKmh = 32, maxSpeedKmh = 61, minSpeedKmh = 4, points = 200, events = listOf(TypeCount("MOB_SOS", 2))),
            PendingData(2, 1, 0), 3_000_000L to 512_000L, rows
        )
        assertTrue(text.contains("Velocidad promedio en movimiento: 32 km/h"))
        assertTrue(text.contains("Puntos registrados: 200"))
        assertTrue(text.contains("Pedido de ayuda (SOS): 2"))
        assertTrue(text.contains("🟢 GPS: Encendido"))
        assertTrue(text.contains("PENDIENTE DE ENVÍO: 3"))
        assertTrue(text.contains("Este recorrido: 500 KB"))
        assertTrue(text.contains("Patente: FFT540"))
    }

    @Test
    fun `seguimiento activo sin registros recientes en rojo`() {
        val now = 30 * 60_000L
        val rows = MetricsReport.checkRows(allOk, TrackingStatus(true, now - 20 * 60_000L, 10 * 60_000L), null, null, now)
        assertFalse(rows.first { it.label == "Último registro" }.ok)
        assertEquals("hace 20 min", rows.first { it.label == "Último registro" }.text)
        val ok = MetricsReport.checkRows(allOk, TrackingStatus(true, now - 60_000L, 10 * 60_000L), null, null, now)
        assertTrue(ok.first { it.label == "Último registro" }.ok)
        val stopped = MetricsReport.checkRows(allOk, TrackingStatus(false, null, 10 * 60_000L), null, null, now)
        assertFalse(stopped.first { it.label == "Seguimiento" }.ok)
    }

    @Test
    fun `texto de pendientes segun el caso`() {
        assertEquals("Revisando…", MetricsReport.pendingHint(null, allOk, null, 0L))
        assertEquals("Todo enviado", MetricsReport.pendingHint(PendingData(0, 0, 0), allOk, null, 0L))
        assertEquals("Guardado en el teléfono. Se envía cuando haya señal", MetricsReport.pendingHint(PendingData(1, 0, 0), allOk.copy(online = false), null, 0L))
        assertEquals("Guardado, pero no se pudo enviar. Avisá al operador", MetricsReport.pendingHint(PendingData(1, 0, 0), allOk.copy(onlineSince = 0L), null, 10 * 60_000L))
    }
}
