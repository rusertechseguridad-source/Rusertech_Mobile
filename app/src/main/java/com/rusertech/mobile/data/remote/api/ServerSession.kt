package com.rusertech.mobile.data.remote.api

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Credencial de `POST /auth` y lectura de su respuesta.
 *
 * Credencial: `base64("<fcmUser>:<activationID>")`, verificada contra el
 * servidor el 08/12/2026 (sin separador o en otro orden responde 401).
 *
 * Respuesta real del 08/12/2026: `usuario` (el fcmUser), `nombre`, `tipo`,
 * `rol`, `zh`, `token` (JWT) y `expires_in` (segundos). Sin `id`, `foto` ni
 * `perfil` todavía (P-84): se leen si llegan.
 */
object ServerSession {
    /** Separador entre el ID de instalación y el código. */
    const val CRED_SEPARATOR = ":"

    const val PROFILE_TRUCK = "truck"
    const val PROFILE_CUSTODY = "custody"

    fun credential(fcmUser: String, activationId: String): String =
        java.util.Base64.getEncoder()
            .encodeToString((fcmUser + CRED_SEPARATOR + activationId).toByteArray(Charsets.UTF_8))

    /** Lo que devuelve `/auth` con 200. */
    data class Session(
        val token: String,
        val name: String,
        val driverId: String,
        /** Foto del conductor en base64 (JPG, PNG o WEBP), si vino. */
        val photoBase64: String?,
        /** [PROFILE_TRUCK] o [PROFILE_CUSTODY]. Sin el campo, camión. */
        val profile: String,
        val config: OperationalConfigDto?
    )

    /**
     * Lee la respuesta de `/auth`. Tolera nombres en español o en inglés y
     * campos que falten: solo el token es obligatorio. null si no hay token.
     */
    fun parse(json: Json, text: String?): Session? {
        val obj = runCatching { json.parseToJsonElement(text ?: return null).jsonObject }.getOrNull()
            ?: return null
        val token = obj.string("token")?.takeIf { it.isNotBlank() } ?: return null
        val profileRaw = (obj.string("perfil") ?: obj.string("profile"))?.trim()?.lowercase()
        val profile = when (profileRaw) {
            "custody", "custodia", "custodia_fisica", "custodia fisica", "custodia física" -> PROFILE_CUSTODY
            else -> PROFILE_TRUCK
        }
        val config = (obj["config"] as? JsonObject)?.let {
            runCatching { json.decodeFromJsonElement(OperationalConfigDto.serializer(), it) }.getOrNull()
        }
        return Session(
            token = token,
            name = (obj.string("nombre") ?: obj.string("name"))?.trim().orEmpty(),
            driverId = obj.string("id")?.trim().orEmpty(),
            photoBase64 = (obj.string("foto") ?: obj.string("photo"))?.takeIf { it.isNotBlank() },
            profile = profile,
            config = config
        )
    }

    /**
     * `assetID` del 201 de `/activate` (`{"assetID":1234}`): segunda clave
     * que el servidor genera al activar. Número o texto; null si no vino.
     */
    fun parseAssetId(json: Json, text: String?): String? {
        val obj = runCatching { json.parseToJsonElement(text ?: return null).jsonObject }.getOrNull()
            ?: return null
        return (obj.string("assetID") ?: obj.string("assetId") ?: obj.string("asset_id"))
            ?.trim()?.takeIf { it.isNotEmpty() && it != "null" }
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.let { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }
}
