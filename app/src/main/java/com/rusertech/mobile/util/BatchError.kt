package com.rusertech.mobile.util

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * 422 de un lote: la API devuelve `index`, la posición del ítem inválido.
 * Desde 1.2.0 un lote puede mezclar patentes (R1): se descarta solo ese ítem
 * y el resto se reenvía (regla 3 aplicada por ítem).
 */
object BatchError {
    private val json = Json { ignoreUnknownKeys = true }

    fun invalidIndex(body: String?, size: Int): Int? = runCatching {
        val obj = json.parseToJsonElement(body ?: return null) as? JsonObject ?: return null
        (obj["index"] as? JsonPrimitive)?.intOrNull?.takeIf { it in 0 until size }
    }.getOrNull()
}
