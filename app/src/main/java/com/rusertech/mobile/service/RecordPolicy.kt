package com.rusertech.mobile.service

import com.rusertech.mobile.domain.model.OperationalConfig

/**
 * Timer de generación (TGEN): cuándo vence, desde cuándo corre el siguiente y
 * cada cuánto se despierta el teléfono. Sin estado ni Android: se prueba en la
 * PC. Todos los tiempos son del reloj monotónico.
 */
internal object RecordPolicy {
    /** Atraso que no corre el ritmo: el próximo vencimiento se cuenta desde el anterior. */
    private const val LATE_TOLERANCE_MS = 2_000L
    /** Ritmo de Android en Doze sin permiso de alarmas exactas ni exención. */
    const val DOZE_INEXACT_MS = 9 * 60_000L
    /** Ídem con el permiso: la cuota del sistema es de 72 por hora. */
    const val DOZE_EXACT_MS = 60_000L

    /**
     * El timer llegó a 0. Con el teléfono en Doze ([dozing]) el procesador
     * solo despierta con cada posición: se registra con la que caiga más cerca
     * de los 30 s, esta o la próxima ([samplingMs] después).
     */
    fun isDue(elapsedMs: Long, samplingMs: Long = 0L, dozing: Boolean = false): Boolean =
        elapsedMs >= OperationalConfig.RECORD_INTERVAL_MS ||
            (dozing && OperationalConfig.RECORD_INTERVAL_MS - elapsedMs <
                elapsedMs + samplingMs - OperationalConfig.RECORD_INTERVAL_MS)

    /**
     * Inicio de la cuenta siguiente a un registro hecho en [nowMs]. A tiempo,
     * se encadena con la anterior: sin esto cada registro sumaría su propia
     * demora y el ritmo se iría a 31 s.
     */
    fun nextStart(startMs: Long, nowMs: Long): Long {
        val due = startMs + OperationalConfig.RECORD_INTERVAL_MS
        return if (nowMs - due in 0..LATE_TOLERANCE_MS) due else nowMs
    }

    /**
     * Hora de un registro, en segundos: nunca la misma que la del anterior
     * ([lastEpoch]). El servidor identifica cada registro por su segundo y
     * descartaría el segundo de los dos, que es el que trae la posición nueva.
     */
    fun uniqueEpoch(epoch: Long, lastEpoch: Long): Long =
        if (lastEpoch - epoch in 0..1) lastEpoch + 1 else epoch

    /**
     * Intervalo de la próxima alarma. Desde Android 12 el sistema da una cuota
     * por hora en Doze; pedir cada 30 s la agota en minutos y después deja
     * huecos de hasta una hora. Espaciadas, llegan parejas.
     */
    fun alarmIntervalMs(quotaApplies: Boolean, canBeExact: Boolean): Long = when {
        !quotaApplies -> OperationalConfig.RECORD_INTERVAL_MS
        canBeExact -> DOZE_EXACT_MS
        else -> DOZE_INEXACT_MS
    }
}
