package com.rusertech.mobile.domain.model

data class LocationPoint(
    val latitude: Double,
    val longitude: Double,
    val accuracy: Float,
    val speed: Float,         // m/s; SPEED_UNKNOWN si el fix no la trae
    val heading: Float,       // grados 0-360
    val altitude: Double,
    val battery: Int,         // 0..100
    val timestamp: Long,      // milisegundos epoch
    val tripId: String? = null, // null si es Seguimiento Libre
    // Registro sin fix nuevo: repite la última posición conocida.
    val isHeartbeat: Boolean = false,
    val fixAgeSeconds: Long? = null // antigüedad del fix al generar el registro
) {
    /** null si el fix no trae velocidad: no es lo mismo que estar detenido. */
    fun speedKmh(): Float? = if (speed >= 0f) speed * 3.6f else null

    companion object {
        /** El GPS no midió la velocidad: no se envía ni se muestra como 0. */
        const val SPEED_UNKNOWN = -1f
    }
}
