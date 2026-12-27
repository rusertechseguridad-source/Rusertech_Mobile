package com.rusertech.mobile.util

import android.net.TrafficStats
import android.os.Process
import com.rusertech.mobile.data.local.prefs.UserPreferences
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Medidor de datos de la app (métricas). Lee el contador del sistema para
 * esta app (bytes enviados + recibidos desde que se prendió el teléfono, por
 * datos móviles y wifi) y lo acumula en las preferencias. Incluye todo lo
 * que usa la app: envíos al servidor, mapa y búsquedas.
 */
object DataUsage {
    /** Lectura y guardado juntos: dos muestras cruzadas parecerían un reinicio del teléfono. */
    private val mutex = Mutex()

    /** Bytes de la app desde el arranque del teléfono, o null si el sistema no lo informa. */
    fun rawBytes(): Long? {
        val uid = Process.myUid()
        val rx = TrafficStats.getUidRxBytes(uid)
        val tx = TrafficStats.getUidTxBytes(uid)
        if (rx == TrafficStats.UNSUPPORTED.toLong() || tx == TrafficStats.UNSUPPORTED.toLong()) return null
        return rx + tx
    }

    /** Suma al medidor lo consumido desde la última lectura. [runKey]: recorrido en curso. */
    suspend fun sample(prefs: UserPreferences, runKey: String?) = mutex.withLock {
        val raw = rawBytes() ?: return@withLock
        prefs.addDataUsage(raw, runKey ?: "")
    }
}
