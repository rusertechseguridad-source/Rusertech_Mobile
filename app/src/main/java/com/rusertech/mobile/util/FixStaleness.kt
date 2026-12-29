package com.rusertech.mobile.util

/** Cuándo la posición del tablero dejó de ser la actual. Es solo lo que ve el conductor. */
object FixStaleness {
    /** Quieto llega una posición cada 25 s como máximo: tolera perder una. */
    const val STALE_AFTER_S = 60L

    /**
     * Minutos sin posición nueva, o null si la que se muestra es la actual.
     * 0: hay posición pero no se puede calcular su antigüedad.
     */
    fun staleMinutes(hasFix: Boolean, ageSeconds: Long?): Long? = when {
        !hasFix -> null
        ageSeconds == null -> 0
        ageSeconds > STALE_AFTER_S -> ageSeconds / 60
        else -> null
    }
}
