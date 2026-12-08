package com.rusertech.mobile.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.media.FaceDetector
import android.net.Uri
import java.io.ByteArrayOutputStream

/**
 * Selfie de la activación: JPEG de hasta [MAX_DIMENSION] px de lado largo y
 * alrededor de [TARGET_MAX_BYTES], con la rotación EXIF aplicada.
 *
 * Como en las apps bancarias, queda solo la cara: se busca con el detector
 * de caras de Android (incluido en el sistema, sin librerías), se recorta un
 * óvalo vertical alrededor de la cabeza y lo de afuera del óvalo se pinta
 * de blanco. No es un recorte de silueta: dentro del óvalo puede quedar un
 * poco del fondo detrás de la cabeza. Si no se encuentra una cara, se usa la
 * foto entera y [Selfie.faceFound] es false.
 *
 * Trabajo pesado: se llama en Dispatchers.IO.
 */
object SelfieProcessor {
    const val MAX_DIMENSION = 640
    const val TARGET_MAX_BYTES = 100 * 1024
    private val QUALITY_STEPS = intArrayOf(85, 75, 65, 55, 45)

    /** Resolución de trabajo para buscar la cara y recortar. */
    private const val WORK_DIMENSION = 1280
    /** Ancho del óvalo en distancias entre ojos (cara entera con pelo y mentón). */
    private const val OVAL_WIDTH_EYES = 3.4f
    /** Alto del óvalo respecto del ancho, igual que la guía en pantalla. */
    private const val OVAL_ASPECT = 1.3f
    /** Altura de los ojos dentro del óvalo, desde arriba (0 = borde superior). */
    private const val EYES_FROM_TOP = 0.46f

    class Selfie(val bitmap: Bitmap, val jpeg: ByteArray, val faceFound: Boolean)

    fun process(context: Context, uri: Uri): Selfie? {
        val decoded = ImageCompressor.decodeOriented(context, uri, WORK_DIMENSION) ?: return null
        val work = fitWithin(decoded, WORK_DIMENSION)
        val face = runCatching { findFace(work) }.getOrNull()
        val cut = if (face != null) ovalCrop(work, face) else null
        val result = fitWithin(cut ?: work, MAX_DIMENSION)
        if (cut != null && cut != result) cut.recycle()
        if (work != result) work.recycle()

        var jpeg = ByteArray(0)
        for (quality in QUALITY_STEPS) {
            jpeg = ByteArrayOutputStream().use { out ->
                result.compress(Bitmap.CompressFormat.JPEG, quality, out)
                out.toByteArray()
            }
            if (jpeg.size <= TARGET_MAX_BYTES) break
        }
        return if (jpeg.isEmpty()) null else Selfie(result, jpeg, faceFound = cut != null)
    }

    /** Achica (nunca agranda) hasta [maxDim] de lado largo. Recicla el original si cambia. */
    private fun fitWithin(src: Bitmap, maxDim: Int): Bitmap {
        val scale = maxDim.toFloat() / maxOf(src.width, src.height)
        if (scale >= 1f) return src
        return Bitmap.createScaledBitmap(src, (src.width * scale).toInt(), (src.height * scale).toInt(), true)
            .also { if (it != src) src.recycle() }
    }

    private class Face(val mid: PointF, val eyes: Float)

    /** La cara más grande con confianza suficiente, o null. */
    private fun findFace(src: Bitmap): Face? {
        // El detector pide RGB_565 y ancho par.
        val evenWidth = src.width - (src.width % 2)
        val rgb = Bitmap.createBitmap(evenWidth, src.height, Bitmap.Config.RGB_565)
        Canvas(rgb).drawBitmap(src, 0f, 0f, null)
        val found = arrayOfNulls<FaceDetector.Face>(3)
        val count = FaceDetector(rgb.width, rgb.height, found.size).findFaces(rgb, found)
        rgb.recycle()
        val best = found.take(count).filterNotNull()
            .filter { it.confidence() >= FaceDetector.Face.CONFIDENCE_THRESHOLD }
            .maxByOrNull { it.eyesDistance() } ?: return null
        val mid = PointF().also { best.getMidPoint(it) }
        return Face(mid, best.eyesDistance())
    }

    /**
     * Óvalo vertical centrado en la cara; afuera, blanco. Si la cara está
     * cerca del borde de la foto, el óvalo no se corre ni se deforma: la
     * parte que cae fuera de la foto queda en blanco. null si la cara es muy
     * chica (lejos de la cámara).
     */
    private fun ovalCrop(src: Bitmap, face: Face): Bitmap? {
        val w = (face.eyes * OVAL_WIDTH_EYES).toInt()
        val h = (w * OVAL_ASPECT).toInt()
        if (w < 120 || h < 150) return null
        val left = face.mid.x - w / 2f
        val top = face.mid.y + h * (0.5f - EYES_FROM_TOP) - h / 2f
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)
        canvas.save()
        canvas.clipPath(Path().apply {
            addOval(RectF(0f, 0f, w.toFloat(), h.toFloat()), Path.Direction.CW)
        })
        canvas.drawBitmap(src, -left, -top, Paint(Paint.FILTER_BITMAP_FLAG))
        canvas.restore()
        return out
    }
}
