package com.rusertech.mobile.util

/**
 * Tramo sin seguimiento por un reinicio del teléfono (hora del teléfono, ms).
 *
 * @property from null: no se sabe cuándo empezó.
 * @property blocked el sistema no dejó arrancar la app; false: la app volvió
 *   sola, pero el teléfono estuvo apagado o sin desbloquear.
 */
data class RebootCut(val from: Long?, val to: Long, val blocked: Boolean)

/**
 * Reconoce un seguimiento cortado por un reinicio. Se compara el número de
 * arranque del teléfono (`Settings.Global.BOOT_COUNT`), que no depende de la
 * hora.
 */
object RebootCutPolicy {
    enum class Cause { NONE, BLOCKED, LOCKED }

    /**
     * Android tarda hasta un par de minutos en avisar que arrancó. Antes de
     * este margen, que la app no haya recibido el aviso no prueba nada.
     */
    const val BOOT_NOTICE_MARGIN_MS = 5 * 60_000L

    /**
     * Con PIN, el aviso de arranque llega recién cuando alguien desbloquea el
     * teléfono. Un reinicio normal entra en este margen y no se avisa.
     */
    const val LOCKED_MIN_GAP_MS = 10 * 60_000L

    /**
     * @param wasTracking había un seguimiento en curso antes de este inicio.
     * @param trackedBoot arranque en el que se registró por última vez.
     * @param notifiedBoot último arranque del que el sistema avisó a la app.
     * @param autostart permiso de autoencendido; null si no se puede leer.
     * @param gapMs tiempo desde el último registro; null si no se sabe.
     */
    fun cause(
        wasTracking: Boolean, trackedBoot: Int?, notifiedBoot: Int?, currentBoot: Int?,
        autostart: Boolean?, uptimeMs: Long, gapMs: Long?
    ): Cause {
        if (!wasTracking || currentBoot == null || trackedBoot == null || trackedBoot == currentBoot) return Cause.NONE
        val blocked = notifiedBoot != currentBoot && when (autostart) {
            // Con el permiso dado, el conductor abrió la app antes que el sistema.
            true -> false
            false -> true
            null -> uptimeMs >= BOOT_NOTICE_MARGIN_MS
        }
        return when {
            blocked -> Cause.BLOCKED
            gapMs != null && gapMs >= LOCKED_MIN_GAP_MS -> Cause.LOCKED
            else -> Cause.NONE
        }
    }
}
