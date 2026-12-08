package com.rusertech.mobile.data.remote.api

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * Lectura de códigos HTTP que dependen del contrato.
 *
 * Un 404 puede ser "el recurso no existe" (respuesta del contrato, con el
 * cuerpo `{"error":"not_found", ...}`) o "la ruta no existe en este
 * servidor" (cuerpo vacío, HTML o el JSON genérico de un framework, como
 * `{"error":"Not Found"}`). Solo el primero autoriza a dar algo
 * por cerrado o a borrar estado local; el segundo se trata como un error
 * pasajero y se reintenta (por ejemplo, mientras el servidor nuevo no tenga
 * el método).
 */
object HttpContract {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun isContract404(code: Int, errorBody: String?): Boolean {
        if (code != 404 || errorBody.isNullOrBlank()) return false
        val obj = runCatching { json.parseToJsonElement(errorBody).jsonObject }.getOrNull() ?: return false
        return obj.text("error") == NOT_FOUND
    }

    /** Valor de `error` en todo 404 del contrato. */
    const val NOT_FOUND = "not_found"

    private fun JsonObject.text(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
}
