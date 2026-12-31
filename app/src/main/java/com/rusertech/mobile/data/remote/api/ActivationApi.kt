package com.rusertech.mobile.data.remote.api

import kotlinx.serialization.Serializable
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.POST

/**
 * 1.3.0: registro del teléfono en el servidor propio. Contrato en
 * docs/CONTRATO_SERVIDOR.md.
 *
 * - `POST /activate` registra el teléfono contra el código de activación que
 *   el operador cargó en la base, con la selfie del conductor. Se hace una
 *   sola vez: 201 con `{"assetID": <número>}` (la app lo guarda), 401
 *   código inválido, 409 código ya usado.
 * - `POST /auth` entrega el token de sesión (`Authorization: Bearer`) a
 *   partir de la credencial armada con el ID de instalación y el código.
 */
@Serializable
data class ActivateRequest(
    /** Código de activación (UUID) que el operador le dio al conductor. */
    val activationID: String,
    /** UUID propio de esta instalación (no es Firebase). */
    val fcmUser: String,
    /** JPEG de la selfie en base64, sin saltos de línea. */
    val selfie: String
)

@Serializable
data class AuthRequest(
    /** base64("fcmUser:activationID"). El servidor lo llamaba `cred` hasta el 12/12/2026. */
    val auth: String
)

/** Cuerpo de error común de la API (`error`, `reason`, `message`). */
@Serializable
data class ApiErrorBody(
    val error: String? = null,
    val reason: String? = null,
    val message: String? = null,
    /** Solo en el 409 `open_authorization` del método 14. */
    val authorization: kotlinx.serialization.json.JsonElement? = null
)

/** Sin credencial: el AuthInterceptor no agrega el Bearer a estas rutas. */
interface ActivationApi {
    @POST(Routes.ACTIVATE)
    suspend fun activate(@Body request: ActivateRequest): Response<ResponseBody>

    @POST(Routes.AUTH)
    suspend fun auth(@Body request: AuthRequest): Response<ResponseBody>
}
