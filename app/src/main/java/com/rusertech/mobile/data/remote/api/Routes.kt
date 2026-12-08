package com.rusertech.mobile.data.remote.api

/**
 * Todas las rutas del servidor, relativas a `BACKEND_BASE_URL`
 * (`app/build.gradle.kts`). Cambiar de servidor es cambiar esa URL y, si
 * hace falta, estas constantes: las interfaces Retrofit las toman de acá y
 * nada fuera de `data/remote/` conoce una ruta.
 *
 * Contrato: `docs/servidor_propio/openapi.yaml`.
 */
object Routes {
    // ── En producción (servidor propio) ─────────────────────────────────
    /** Activar el teléfono, una sola vez (código + selfie). */
    const val ACTIVATE = "activate"
    /** Token de sesión. */
    const val AUTH = "auth"

    // ── Propuestas al servidor (P-84): todavía no existen ───────────────
    /** Canjear el código por viaje o seguimiento libre. */
    const val CODE = "code"
    /** Autorización vigente del teléfono. */
    const val CODE_ACTIVE = "code/active"
    /** Cerrar la autorización (fin del viaje o del seguimiento). */
    const val CODE_CLOSE = "code/{id}/close"
    /** Un punto GPS o un evento (incluido el SOS). */
    const val POINT = "point"
    /** Lote de la cola offline (1 a 50 puntos o eventos). */
    const val POINTS = "points"
    /** Crear un viaje. */
    const val TRIP = "trip"
    /** Viaje en curso de una patente. */
    const val TRIP_ACTIVE = "trip/active"
    /** Finalizar un viaje. */
    const val TRIP_END = "trip/{id}/end"
    /** Foto de carga. */
    const val PHOTO = "photo"

    // ── Solo para teléfonos 1.1.x (API anterior) ────────────────────────
    const val LOGIN = "api/v1/mobile/login"

    /** Rutas que van sin credencial: el interceptor no les agrega el Bearer. */
    val NO_CREDENTIAL = setOf(ACTIVATE, AUTH, LOGIN)

    /**
     * true si [encodedPath] (de la URL del pedido) es una de [routes]. Compara
     * por el final, así funciona también con una URL base con prefijo
     * (`https://host/api/`).
     */
    fun matches(encodedPath: String, routes: Set<String>): Boolean {
        val path = encodedPath.trimEnd('/')
        return routes.any { path == "/$it" || path.endsWith("/$it") }
    }
}
