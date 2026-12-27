package com.rusertech.mobile.service

import android.location.Location
import kotlin.math.abs

/**
 * Desplazamiento en una ventana de tiempo, para detectar movimiento lento
 * (a pie, maniobras en playa de carga, tránsito a paso de hombre).
 *
 * Comparar cada fix solo contra el anterior falla cuando los fixes llegan
 * seguidos: caminando a ~1,3 m/s con fixes cada 5 s, cada salto es de ~6 m,
 * por debajo del desplazamiento mínimo, y el movimiento real queda invisible.
 * Acá se compara contra el fix de hace unos [windowMs]: el desplazamiento acumulado en ~30 s sí es claro (~40 m).
 *
 * Contra el jitter de GPS estacionado, el desplazamiento tiene que superar
 * también la suma de las precisiones de ambos fixes: con fixes malos
 * (40–50 m) el ruido no alcanza para declarar movimiento.
 *
 * Dos usos con umbrales distintos:
 *  - LocationManager (umbral por defecto, 25 m): solo la CADENCIA de
 *    muestreo. A pie el intervalo se mantiene en modo movimiento y el
 *    recorrido queda bien registrado; no dispara eventos.
 *  - TrackingService (umbral de vehículo): evidencia de que el VEHÍCULO se
 *    mueve, para paradas y auto-resume. Caminar no la alcanza.
 */
class MotionWindow(
    private val windowMs: Long = WINDOW_MS,
    private val minDisplacementM: Float = MIN_DISPLACEMENT_M
) {
    companion object {
        const val WINDOW_MS = 30_000L
        const val MIN_DISPLACEMENT_M = 25f
        // Tolerancia de edad de la referencia: en reposo los fixes llegan cada
        // ~25 s, y hasta 3 s antes. Sin margen se compararía contra el de
        // ~50 s, y el umbral de vehículo (200 m) se alcanzaría a la mitad de
        // velocidad. Con fixes seguidos se toma el más cercano a la ventana.
        private const val AGE_TOLERANCE_MS = 9_000L
        // Se conservan fixes hasta el triple de la ventana: alcanza para tener
        // siempre una referencia y acota la memoria.
        private const val KEEP_MS = WINDOW_MS * 3
    }

    private val fixes = ArrayDeque<Location>()

    /**
     * Registra [loc] y devuelve true si, respecto de la referencia de la
     * ventana, hubo un desplazamiento franco. false si no hay referencia aún.
     */
    fun addAndCheck(loc: Location): Boolean {
        val now = loc.elapsedRealtimeNanos / 1_000_000
        fun age(fix: Location) = now - fix.elapsedRealtimeNanos / 1_000_000
        // Referencia: de los que tienen edad suficiente, el más cercano a windowMs.
        val reference = fixes.filter { age(it) >= windowMs - AGE_TOLERANCE_MS }.minByOrNull { abs(age(it) - windowMs) }
        fixes.addLast(loc)
        while (fixes.isNotEmpty() && now - fixes.first().elapsedRealtimeNanos / 1_000_000 > KEEP_MS) {
            fixes.removeFirst()
        }
        if (reference == null) return false
        val displacement = reference.distanceTo(loc)
        val noise = reference.accuracy + loc.accuracy
        return displacement >= minDisplacementM && displacement > noise
    }

    fun clear() = fixes.clear()
}
