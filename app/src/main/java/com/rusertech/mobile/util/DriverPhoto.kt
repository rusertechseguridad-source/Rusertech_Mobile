package com.rusertech.mobile.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File

/**
 * Foto del conductor que se muestra chica arriba del menú y del seguimiento:
 * la que devuelve /auth o, si no vino, la selfie de la activación. Vive en el
 * almacenamiento privado de la app (fuera del respaldo, ver
 * data_extraction_rules.xml) y se borra al dar de baja el teléfono.
 */
object DriverPhoto {
    private const val FILE_NAME = "driver_photo"

    fun file(context: Context): File = File(context.filesDir, FILE_NAME)

    /** Guarda los bytes si son una imagen que Android puede leer. */
    fun save(context: Context, bytes: ByteArray): Boolean {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return false
        return runCatching {
            // El temporal va al caché (fuera de respaldos y traspasos).
            val tmp = File(context.cacheDir, "$FILE_NAME.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(file(context))) { file(context).writeBytes(bytes); tmp.delete() }
            true
        }.getOrDefault(false)
    }

    /** Miniatura de hasta [maxDim] px. Se llama fuera del hilo principal. */
    fun load(context: Context, maxDim: Int): Bitmap? {
        val f = file(context)
        if (!f.exists()) return null
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.path, bounds)
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxDim) sample *= 2
            BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample })
        }.getOrNull()
    }

    fun delete(context: Context) {
        runCatching { file(context).delete() }
    }
}
