package com.rusertech.mobile.data.remote.api

import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.POST

interface TrackingApi {

    /**
     * Servidor propio: `POST /ingest` con una lista de [IngestPoint] y el
     * Bearer (lo agrega AuthInterceptor). 200 = `{"accepted": n}`. Es el único
     * envío de datos: posiciones, eventos y fotos.
     */
    @POST(Routes.INGEST)
    suspend fun ingestPoints(@Body points: List<IngestPoint>): Response<IngestResponse>
}
