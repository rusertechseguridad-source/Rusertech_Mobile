package com.rusertech.mobile.data.repository

/**
 * Ventana de SOS repetido (A2). Un conductor en pánico aprieta varias veces y
 * cada SOS genera un aviso al operador: dentro de [windowMs] desde el SOS que
 * se creó, una nueva pulsación del mismo conductor reutiliza aquel resultado en
 * lugar de crear otro evento.
 *
 * Excepción: si el SOS vigente salió sin un fix reciente y ahora hay uno, la
 * pulsación crea un SOS nuevo. Así el operador recibe la posición actual; como
 * mucho sale un aviso de más, nunca uno de menos.
 *
 * La ventana cuenta desde la pulsación que creó el SOS vigente y no se estira
 * con las siguientes. [clock] es un reloj monotónico (en la app,
 * `SystemClock.elapsedRealtime`): cambiar la hora del teléfono no la altera.
 *
 * Seguro entre hilos: todas las operaciones son sincronizadas.
 */
internal class SosRepeatGuard<T : Any>(
    private val windowMs: Long,
    private val clock: () -> Long
) {
    private class Entry<T>(val key: String, val atMs: Long, val hadFreshFix: Boolean, val result: T)

    private var current: Entry<T>? = null

    /**
     * Devuelve el resultado del SOS vigente si hay que reutilizarlo. Si no,
     * registra [mine] como el SOS vigente y devuelve null: hay que crear el
     * evento.
     *
     * @param key conductor (documento y patente).
     * @param hasFreshFix si en esta pulsación hay un fix reciente.
     */
    @Synchronized
    fun claimOrReuse(key: String, hasFreshFix: Boolean, mine: T): T? {
        val now = clock()
        val last = current
        val reuse = last != null &&
            last.key == key &&
            now - last.atMs in 0 until windowMs &&
            (last.hadFreshFix || !hasFreshFix)
        if (reuse) return last!!.result
        current = Entry(key, now, hasFreshFix, mine)
        return null
    }

    /** Libera la ventana si [mine] es el SOS vigente (por ejemplo, porque no se pudo guardar). */
    @Synchronized
    fun release(mine: T) {
        if (current?.result === mine) current = null
    }
}
