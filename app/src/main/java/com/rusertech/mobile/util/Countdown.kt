package com.rusertech.mobile.util

/** Cuentas regresivas de la pantalla principal (TGEN y TDESP). */
object Countdown {
    /** Segundos que faltan para [targetMs], redondeados hacia arriba: 0 solo al vencer. */
    fun secondsLeft(targetMs: Long, nowMs: Long): Int =
        ((targetMs - nowMs).coerceAtLeast(0L) + 999L).div(1000L).toInt()

    /**
     * Milisegundos hasta la próxima marca de un timer que vence cada [periodMs]
     * desde [anchorMs]. Nunca 0: justo en la marca, la próxima es la siguiente.
     */
    fun untilNextTick(anchorMs: Long, periodMs: Long, nowMs: Long): Long =
        periodMs - Math.floorMod(nowMs - anchorMs, periodMs)
}
