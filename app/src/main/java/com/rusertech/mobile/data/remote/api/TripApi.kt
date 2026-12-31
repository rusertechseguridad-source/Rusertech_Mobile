package com.rusertech.mobile.data.remote.api

import kotlinx.serialization.Serializable
import retrofit2.Response
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Path

/** Cierre de un viaje de 1.1.x (API anterior). Los viajes nuevos: [TripAuthorizationApi]. */
@Serializable
data class TripResponse(
    val tripId: String,
    val status: String
)

interface TripApi {
    @POST(Routes.LEGACY_TRIP_COMPLETE)
    suspend fun completeTrip(
        @Header("X-Hub-Api-Key") apiKey: String?,
        @Path("id") tripId: String
    ): Response<TripResponse>
}
