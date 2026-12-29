package com.rusertech.mobile.util

/** Aviso sobre un teléfono que no deja trabajar a la app en segundo plano. Se muestra uno solo. */
enum class BackgroundNotice {
    /** Hay avisos guardados que no salen. */
    UNSENT,
    /** El teléfono se reinició y el sistema no dejó volver a la app. */
    REBOOT_CUT,
    /** Un aviso salió con demora porque el sistema había cerrado la app. */
    LATE,
    /** El seguimiento volvió solo, pero el teléfono estuvo apagado o sin desbloquear. */
    REBOOT_LOCKED,
    /** El permiso de autoencendido está apagado: el próximo reinicio corta el seguimiento. */
    AUTOSTART_OFF;

    companion object {
        /**
         * Primero lo que está sin enviar ahora, después lo que ya pasó y al
         * final lo que puede pasar.
         *
         * @param credentialProblem clave rechazada: los avisos no salen por la
         *   clave y el ajuste del teléfono no lo resuelve.
         * @param autostart permiso de autoencendido; null si no se puede leer.
         */
        fun choose(
            oemKillsApps: Boolean, revoked: Boolean, credentialProblem: Boolean,
            stuckUnsent: Boolean, rebootCut: RebootCut?, lateDelivery: Boolean, autostart: Boolean?
        ): BackgroundNotice? = when {
            revoked -> null
            stuckUnsent && oemKillsApps && !credentialProblem -> UNSENT
            rebootCut?.blocked == true && autostart != true -> REBOOT_CUT
            lateDelivery && oemKillsApps && !credentialProblem -> LATE
            rebootCut?.blocked == false -> REBOOT_LOCKED
            autostart == false -> AUTOSTART_OFF
            else -> null
        }
    }
}
