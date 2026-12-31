package com.rusertech.mobile.data.remote.api

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path

@Serializable
data class StartTripRequest(val tripID: String)

/** Viaje o seguimiento abierto en este teléfono. */
data class TripAuthorization(
    val authorizationID: String,
    /** "trip" o "free"; null = no vino. */
    val operationType: String? = null,
    /** "truck" o "custody". */
    val profile: String = "truck",
    val plate: String = "",
    val tripID: String? = null,
    val config: OperationalConfigDto? = null
) {
    companion object {
        /** El id va en la ruta del cierre: con otro carácter no se podría cerrar. */
        private val VALID_ID = Regex("[A-Za-z0-9_-]{1,64}")

        fun parse(json: Json, text: String?): TripAuthorization? =
            text?.let { runCatching { json.parseToJsonElement(it.trim()) }.getOrNull() }?.let { parse(json, it) }

        /**
         * Solo `authorizationID` es obligatorio. Los ids pueden venir como texto
         * o número, el resto puede faltar o ser null, y una `config` ilegible se
         * ignora: el servidor ya abrió el viaje, no se rechaza por un detalle.
         */
        fun parse(json: Json, element: JsonElement): TripAuthorization? {
            val o = element as? JsonObject ?: return null
            fun text(key: String) = (o[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.trim().orEmpty()
            return TripAuthorization(
                authorizationID = text("authorizationID").takeIf { VALID_ID.matches(it) } ?: return null,
                operationType = text("operationType").ifEmpty { null },
                profile = text("profile").ifEmpty { "truck" },
                plate = text("plate"),
                tripID = text("tripID").ifEmpty { null },
                config = (o["config"] as? JsonObject)?.let {
                    runCatching { json.decodeFromJsonElement(OperationalConfigDto.serializer(), it) }.getOrNull()
                }
            )
        }
    }
}

@Serializable
data class CloseAuthorizationRequest(val closedAt: String)

/**
 * Viajes del conductor: los asigna y autoriza el servidor; nadie escribe un
 * código. El Bearer lo agrega AuthInterceptor.
 */
interface TripAuthorizationApi {
    /** Bandeja: el viaje para iniciar y los programados ([PendingTrip]). */
    @GET(Routes.TRIP)
    suspend fun trips(): Response<ResponseBody>

    /** Inicia un viaje autorizado; devuelve un [TripAuthorization]. */
    @POST(Routes.TRIP)
    suspend fun start(@Body request: StartTripRequest): Response<ResponseBody>

    /** Idempotente: 200, 409 y 404 significan "cerrada". Vale el código; el cuerpo no se lee. */
    @POST(Routes.TRIP_CLOSE)
    suspend fun close(
        @Path("id") authorizationId: String,
        @Body request: CloseAuthorizationRequest
    ): Response<ResponseBody>

    /**
     * Devuelve el viaje abierto o el literal `null`. Se lee como texto porque
     * el conversor no decodifica un `null` en la raíz.
     */
    @GET(Routes.TRIP_ACTIVE)
    suspend fun active(): Response<ResponseBody>
}
