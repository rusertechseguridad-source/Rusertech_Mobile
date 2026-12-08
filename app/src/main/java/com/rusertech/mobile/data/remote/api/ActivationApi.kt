package com.rusertech.mobile.data.remote.api

import kotlinx.serialization.Serializable
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Path

/** Método 12: pedido de activación del teléfono. Nombres de campo fijados por contrato. */
@Serializable
data class ActivationRequest(
    /** UUID propio de la instalación (no es Firebase). */
    val fcmUser: String,
    val documentID: String,
    val name: String,
    /** CUIT de la empresa, 11 dígitos. */
    val tenantID: String
)

@Serializable
data class ActivationRequestResponse(val requestID: String)

@Serializable
data class ActivationDriver(val documentID: String = "", val name: String = "")

/**
 * Método 13. `status` ∈ pending / approved / rejected / expired.
 * `deviceToken` llega solo en `approved` y hasta la primera llamada con Bearer.
 */
@Serializable
data class ActivationStatus(
    val status: String,
    val checkAfterSeconds: Int? = null,
    val deviceToken: String? = null,
    val driver: ActivationDriver? = null,
    val config: OperationalConfigDto? = null,
    val reason: String? = null
)

/** Cuerpo de error común de la API (`error`, `reason`, `message`). */
@Serializable
data class ApiErrorBody(
    val error: String? = null,
    val reason: String? = null,
    val message: String? = null,
    /** Solo en el 409 `open_authorization` del método 14. */
    val authorization: TripAuthorization? = null
)

/** Activación por teléfono (métodos 12 y 13): sin credencial. */
interface ActivationApi {
    @POST("api/v1/mobile/activate")
    suspend fun activate(@Body request: ActivationRequest): Response<ActivationRequestResponse>

    /** Sin el `X-Installation-Id` correcto la API responde 404. */
    @GET("api/v1/mobile/activate/{requestID}")
    suspend fun activationStatus(
        @Header("X-Installation-Id") installationId: String,
        @Path("requestID") requestId: String
    ): Response<ActivationStatus>
}
