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
    /**
     * Posiciones, eventos y fotos, con su eventID (10/12/2026). Formato en
     * `IngestPoint.kt` (`IngestMapper`).
     */
    const val INGEST = "ingest"

    // ── Propuestas al servidor (P-84): todavía no existen ───────────────
    /** GET: viajes del conductor. POST: iniciar uno autorizado. */
    const val TRIP = "trip"
    /** Viaje o seguimiento abierto en este teléfono. */
    const val TRIP_ACTIVE = "trip/active"
    /** Cerrarlo (fin del viaje o del seguimiento). */
    const val TRIP_CLOSE = "trip/{id}/close"

    // ── Solo para teléfonos 1.1.x (API anterior) ────────────────────────
    const val LOGIN = "api/v1/mobile/login"
    const val LEGACY_TRIP_COMPLETE = "api/v1/trips/{id}/complete"

    /** Rutas que van sin credencial: el interceptor no les agrega el Bearer. */
    val NO_CREDENTIAL = setOf(ACTIVATE, AUTH, LOGIN)

    /** true si es un pedido de los viajes: la bandeja, el abierto, iniciar o cerrar. */
    fun isTrip(encodedPath: String): Boolean = matches(encodedPath, setOf(TRIP, TRIP_ACTIVE)) ||
        TRIP_CLOSE_PATH.containsMatchIn(encodedPath.trimEnd('/'))

    private val TRIP_CLOSE_PATH = Regex("/trip/[^/]+/close$")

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
