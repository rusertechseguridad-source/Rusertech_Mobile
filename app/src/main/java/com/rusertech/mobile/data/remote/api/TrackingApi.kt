package com.rusertech.mobile.data.remote.api

import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.Header
import retrofit2.http.POST

interface TrackingApi {

    /**
     * Servidor propio: `POST /ingest` con una lista de [IngestPoint] y el
     * Bearer (lo agrega AuthInterceptor). 200 = `{"received": n}`.
     */
    @POST(Routes.INGEST)
    suspend fun ingestPoints(@Body points: List<IngestPoint>): Response<IngestResponse>

    /**
     * Endpoint ÚNICO de ingesta — mismo que usan los HUB GPS.
     * Autenticación: 1.2.0 con el Bearer del teléfono (lo agrega AuthInterceptor,
     * apiKey = null); 1.1.x con X-Hub-Api-Key (API Key del avl_user mobile).
     */
    @POST(Routes.POINT)
    suspend fun ingest(
        @Header("X-Hub-Api-Key") apiKey: String?,
        @Body payload: HubRawPayload
    ): Response<Unit>

    /**
     * Envío en lote — múltiples puntos en un solo request.
     */
    @POST(Routes.POINTS)
    suspend fun ingestBatch(
        @Header("X-Hub-Api-Key") apiKey: String?,
        @Body payload: List<HubRawPayload>
    ): Response<Unit>
}
