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
    /** Desplazamiento mínimo para guardar un punto del recorrido en el teléfono. */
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
         * Timer de generación (TGEN): con el seguimiento activo sale un
         * registro cada 30 s, ni antes ni después, haya o no GPS (Gustavo y
         * Matías, 26 y 31/12/2026). No es configurable.
         */
        const val RECORD_INTERVAL_MS = 30_000L

        /**
         * Tope del muestreo GPS: un poco menos que [RECORD_INTERVAL_MS], para
         * que con señal el registro de los 30 s lleve siempre un fix nuevo.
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
