package com.rusertech.mobile.service

import com.rusertech.mobile.domain.model.OperationalConfig

/**
 * Cuándo se guarda una posición y cada cuánto se despierta el teléfono para un
 * latido. Sin estado ni Android: se prueba en la PC.
 */
internal object RecordPolicy {
    /** Demora tolerada de Fused respecto del intervalo pedido. */
    private const val SAMPLING_JITTER_MS = 3_000L
    /** Ritmo de Android en Doze sin permiso de alarmas exactas ni exención. */
    const val DOZE_INEXACT_MS = 9 * 60_000L
    /** Ídem con el permiso: la cuota del sistema es de 72 por hora. */
    const val DOZE_EXACT_MS = 60_000L

    /**
     * Quieto no se guarda cada fix, pero sí cuando esperar al siguiente
     * ([samplingMs]) pasaría los 30 s: así, con señal, el registro es una
     * posición y no un latido. Después de un latido se guarda el primer fix.
     */
    fun shouldSave(moving: Boolean, elapsedMs: Long, samplingMs: Long, afterHeartbeat: Boolean): Boolean =
        moving || afterHeartbeat ||
            elapsedMs + samplingMs + SAMPLING_JITTER_MS > OperationalConfig.RECORD_INTERVAL_MS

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
