package com.rusertech.mobile.data.remote.api

import kotlinx.serialization.Serializable
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path

@Serializable
data class TripAuthorizationRequest(val tripCode: String)

/** Autorización abierta (métodos 14 y 16). */
@Serializable
data class TripAuthorization(
    val authorizationID: String,
    /** "trip" o "free". */
    val operationType: String,
    /** "truck" o "custody". */
    val profile: String = "truck",
    val plate: String,
    val tripID: String? = null,
    val expiresAt: String? = null,
    val config: OperationalConfigDto? = null
)

@Serializable
data class CloseAuthorizationRequest(val closedAt: String)

@Serializable
data class CloseAuthorizationResponse(
    val authorizationID: String? = null,
    val closedAt: String? = null,
    val tripID: String? = null
)

/** Autorización por viaje (métodos 14 a 16). El Bearer lo agrega AuthInterceptor. */
interface TripAuthorizationApi {
    @POST("api/v1/mobile/trip-authorizations")
    suspend fun redeem(@Body request: TripAuthorizationRequest): Response<TripAuthorization>

    /** Idempotente: 200, 409 y 404 significan "cerrada". */
    @POST("api/v1/mobile/trip-authorizations/{authorizationID}/close")
    suspend fun close(
        @Path("authorizationID") authorizationId: String,
        @Body request: CloseAuthorizationRequest
    ): Response<CloseAuthorizationResponse>

    /**
     * Devuelve la autorización o el literal `null`. Se lee como texto porque
     * el conversor no decodifica un `null` en la raíz.
     */
    @GET("api/v1/mobile/trip-authorizations/active")
    suspend fun active(): Response<ResponseBody>
}
