package com.rusertech.mobile.domain.model

/**
 * Parámetros operativos del tracking, configurables por tenant desde el
 * backend (llegan en la respuesta de login) con default local para cada uno.
 *
 * Regla de tolerancia: si el backend no envía la configuración —o la envía
 * parcial—, la app opera con estos defaults sin ningún error. La ausencia de
 * configuración remota es un estado normal, no una falla.
 *
 * El contrato de intercambio está documentado en docs/openapi.yaml (OperationalConfig).
 */
data class OperationalConfig(
    /** Minutos detenido sin declarar antes de emitir MOB_STOP. */
    val stopThresholdMinutes: Int = 5,
    /** Intervalo de muestreo GPS en movimiento. */
    val intervalMovingSeconds: Int = 5,
    /** Intervalo de muestreo GPS detenido. */
    val intervalIdleSeconds: Int = 25,
    /** Desplazamiento mínimo para persistir un punto. */
    val minDisplacementMeters: Float = 10f,
    /** Precisión máxima aceptada de un fix; peores se descartan. */
    val maxAccuracyMeters: Float = 50f,
    /** Minutos de movimiento continuo para el MOB_RESUME automático. */
    val autoResumeMinutes: Int = 3,
) {
    val stopThresholdMs: Long get() = stopThresholdMinutes * 60_000L
    val intervalMovingMs: Long get() = (intervalMovingSeconds * 1_000L).coerceAtMost(MAX_SAMPLING_MS)
    val intervalIdleMs: Long get() = (intervalIdleSeconds * 1_000L).coerceAtMost(MAX_SAMPLING_MS)
    val autoResumeMs: Long get() = autoResumeMinutes * 60_000L

    companion object {
        /**
         * Con el seguimiento activo nunca pasa más de esto sin un registro,
         * haya o no GPS (Gustavo y Matías, 26/12/2026). No es configurable.
         */
        const val RECORD_INTERVAL_MS = 30_000L

        /**
         * Tope del muestreo GPS: un poco menos que [RECORD_INTERVAL_MS], para
         * que con señal el registro de los 30 s sea una posición y no un
         * latido.
         */
        const val MAX_SAMPLING_MS = 25_000L

        /**
         * Defaults del perfil de custodia (docs/PERFILES.md): muestreo más
         * frecuente y paradas detectadas antes. Lo que mande el servidor pisa
         * cada valor.
         */
        val CUSTODY = OperationalConfig(
            stopThresholdMinutes = 3,
            intervalMovingSeconds = 5,
            intervalIdleSeconds = 15
        )
    }
}
