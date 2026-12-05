package com.rusertech.mobile.ui.map

import org.osmdroid.util.GeoPoint
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Geometría del trazo del mapa — SOLO presentación, nunca dato. En un
 * producto de custodia el recorrido es evidencia: los puntos crudos no se
 * alteran, las flechas, los marcadores y la capa "Puntos" usan las
 * posiciones crudas, y a Room/servidor no llega nada de esto. Sin map
 * matching contra calles.
 *
 * Dos pasos:
 *  1. Simplificación Douglas-Peucker con tolerancia de [SIMPLIFY_TOLERANCE_M]:
 *     descarta los vértices que se apartan menos que eso de la línea entre
 *     sus vecinos, que es el jitter normal del GPS (±5–15 m a pie o en
 *     tránsito lento). Sin este paso, la curva pasaba por cada punto
 *     ruidoso y dibujaba ondulaciones y rulos que no existieron.
 *  2. Catmull-Rom CENTRÍPETA (alfa 0,5) sobre los vértices que quedan: a
 *     diferencia de la uniforme, no genera bucles ni sobrepasos cuando los
 *     vértices están a distancias muy distintas.
 *
 * Los tramos más largos que [MAX_SEGMENT_M] (huecos de señal) cortan el
 * trazo en corridas independientes y se dibujan rectos: inventar una curva
 * ahí sería inventar recorrido.
 */
object TrailGeometry {
    const val SIMPLIFY_TOLERANCE_M = 8.0
    const val MAX_SEGMENT_M = 200.0
    private const val SAMPLES = 6
    // Por encima de este tamaño se dibuja solo simplificado (rendimiento).
    private const val MAX_POINTS_TO_SPLINE = 3000

    fun smooth(points: List<GeoPoint>): List<GeoPoint> {
        if (points.size < 3) return points
        val out = ArrayList<GeoPoint>(points.size * 2)
        for (run in splitAtGaps(points)) {
            val simplified = simplify(run, SIMPLIFY_TOLERANCE_M)
            val drawn = if (simplified.size >= 3 && simplified.size <= MAX_POINTS_TO_SPLINE) {
                centripetal(simplified)
            } else simplified
            // Entre corridas, la unión queda recta (último de una → primero
            // de la siguiente): es el hueco de señal.
            out.addAll(drawn)
        }
        return out
    }

    /** Corta la lista donde dos puntos consecutivos distan más que MAX_SEGMENT_M. */
    private fun splitAtGaps(points: List<GeoPoint>): List<List<GeoPoint>> {
        val runs = mutableListOf<MutableList<GeoPoint>>(mutableListOf(points.first()))
        for (i in 1 until points.size) {
            if (points[i - 1].distanceToAsDouble(points[i]) > MAX_SEGMENT_M) runs.add(mutableListOf())
            runs.last().add(points[i])
        }
        return runs
    }

    // --- Proyección local en metros (equirectangular, precisa a escala ciudad)

    private class XY(val x: Double, val y: Double)

    private const val M_PER_DEG_LAT = 111_320.0

    private fun project(points: List<GeoPoint>): Pair<List<XY>, (XY) -> GeoPoint> {
        val lat0 = points.first().latitude
        val lon0 = points.first().longitude
        val mPerDegLon = M_PER_DEG_LAT * cos(Math.toRadians(lat0))
        val xy = points.map { XY((it.longitude - lon0) * mPerDegLon, (it.latitude - lat0) * M_PER_DEG_LAT) }
        val back: (XY) -> GeoPoint = { GeoPoint(lat0 + it.y / M_PER_DEG_LAT, lon0 + it.x / mPerDegLon) }
        return xy to back
    }

    // --- Douglas-Peucker (iterativo, sin recursión profunda)

    fun simplify(points: List<GeoPoint>, toleranceM: Double): List<GeoPoint> {
        if (points.size < 3) return points
        val (xy, _) = project(points)
        val keep = BooleanArray(points.size)
        keep[0] = true
        keep[points.size - 1] = true
        val stack = ArrayDeque<IntArray>()
        stack.addLast(intArrayOf(0, points.size - 1))
        while (stack.isNotEmpty()) {
            val (a, b) = stack.removeLast().let { it[0] to it[1] }
            var maxD = 0.0
            var idx = -1
            for (i in a + 1 until b) {
                val d = distanceToSegment(xy[i], xy[a], xy[b])
                if (d > maxD) { maxD = d; idx = i }
            }
            if (idx >= 0 && maxD > toleranceM) {
                keep[idx] = true
                stack.addLast(intArrayOf(a, idx))
                stack.addLast(intArrayOf(idx, b))
            }
        }
        return points.filterIndexed { i, _ -> keep[i] }
    }

    private fun distanceToSegment(p: XY, a: XY, b: XY): Double {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val len2 = dx * dx + dy * dy
        if (len2 == 0.0) return hypot(p.x - a.x, p.y - a.y)
        val t = (((p.x - a.x) * dx + (p.y - a.y) * dy) / len2).coerceIn(0.0, 1.0)
        return hypot(p.x - (a.x + t * dx), p.y - (a.y + t * dy))
    }

    private fun hypot(x: Double, y: Double) = sqrt(x * x + y * y)

    // --- Catmull-Rom centrípeta (Barry-Goldman), alfa = 0,5

    private fun centripetal(points: List<GeoPoint>): List<GeoPoint> {
        val (xy, back) = project(points)
        val out = ArrayList<GeoPoint>(points.size * SAMPLES + 1)
        out.add(points.first())
        for (i in 0 until xy.size - 1) {
            // Extremos duplicados en los bordes (spline local).
            val p0 = xy.getOrElse(i - 1) { xy[i] }
            val p1 = xy[i]
            val p2 = xy[i + 1]
            val p3 = xy.getOrElse(i + 2) { xy[i + 1] }
            val t0 = 0.0
            val t1 = t0 + knot(p0, p1)
            val t2 = t1 + knot(p1, p2)
            val t3 = t2 + knot(p2, p3)
            for (s in 1 until SAMPLES) {
                val t = t1 + (t2 - t1) * s / SAMPLES
                out.add(back(barryGoldman(p0, p1, p2, p3, t0, t1, t2, t3, t)))
            }
            // El nodo siguiente se agrega exacto: la curva pasa por cada
            // vértice simplificado.
            out.add(points[i + 1])
        }
        return out
    }

    // Distancia^0,5; un piso evita divisiones por cero con puntos repetidos.
    private fun knot(a: XY, b: XY): Double = hypot(b.x - a.x, b.y - a.y).pow(0.5).coerceAtLeast(1e-3)

    private fun lerp(a: XY, b: XY, ta: Double, tb: Double, t: Double): XY {
        val wa = (tb - t) / (tb - ta)
        val wb = (t - ta) / (tb - ta)
        return XY(wa * a.x + wb * b.x, wa * a.y + wb * b.y)
    }

    private fun barryGoldman(
        p0: XY, p1: XY, p2: XY, p3: XY,
        t0: Double, t1: Double, t2: Double, t3: Double, t: Double
    ): XY {
        val a1 = lerp(p0, p1, t0, t1, t)
        val a2 = lerp(p1, p2, t1, t2, t)
        val a3 = lerp(p2, p3, t2, t3, t)
        val b1 = lerp(a1, a2, t0, t2, t)
        val b2 = lerp(a2, a3, t1, t3, t)
        return lerp(b1, b2, t1, t2, t)
    }
}
