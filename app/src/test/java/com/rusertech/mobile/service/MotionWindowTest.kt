package com.rusertech.mobile.service

import android.location.Location
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** 200 m en ~30 s: un vehículo los hace; una caminata, no. */
@RunWith(RobolectricTestRunner::class)
class MotionWindowTest {
    /** Recorrido recto a [speedMs] con un fix cada tantos segundos. */
    private fun moves(speedMs: Double, everyS: List<Int>, threshold: Float = 200f): Boolean {
        val window = MotionWindow(minDisplacementM = threshold)
        var t = 1_000L
        var last = false
        for (step in listOf(0) + everyS) {
            t += step
            last = window.addAndCheck(Location("test").apply {
                latitude = -34.6 + speedMs * t / 111_195.0
                longitude = -58.4
                accuracy = 5f
                elapsedRealtimeNanos = t * 1_000_000_000L
            })
        }
        return last
    }

    /** Fixes en reposo, algunos adelantados: nunca se compara contra ~50 s. */
    @Test fun idleCadenceKeepsTheThreshold() {
        for (cadence in listOf(listOf(25, 25, 25), listOf(25, 25, 22), listOf(25, 24, 28))) {
            assertEquals("5 m/s con $cadence", false, moves(5.0, cadence))
            assertEquals("10 m/s con $cadence", true, moves(10.0, cadence))
        }
    }

    /** Con un fix cada 5 s la ventana sigue siendo de 30 s. */
    @Test fun movingCadenceUsesThirtySeconds() {
        assertEquals(true, moves(7.0, List(10) { 5 }))
        assertEquals("caminando sostiene el muestreo", true, moves(1.0, List(10) { 5 }, threshold = 25f))
    }
}
