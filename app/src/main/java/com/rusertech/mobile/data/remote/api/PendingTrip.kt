package com.rusertech.mobile.data.remote.api

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.OffsetDateTime

/** Un viaje de la bandeja (`GET /trip`). */
data class PendingTrip(
    val id: String,
    /** El administrador lo autorizó: se puede iniciar. Si no, se ve en gris. */
    val enabled: Boolean,
    /** Seguimiento libre: sin origen ni destino. */
    val isFree: Boolean = false,
    val plate: String = "",
    val origin: String = "",
    val destination: String = "",
    /** Salida programada (ms UTC); null = sin fecha. */
    val scheduledAt: Long? = null
) {
    companion object {
        /**
         * Lee la lista. Acepta el id como texto o como número y saltea los
         * elementos sin id. `null` es una lista vacía. Devuelve null si la
         * respuesta no es una lista o si ninguno de sus viajes trae id: no se
         * puede decir "sin viajes" cuando no se entendió.
         */
        fun parseList(json: Json, text: String): List<PendingTrip>? {
            val root = runCatching { json.parseToJsonElement(text.trim()) }.getOrNull() ?: return null
            if (root is JsonNull) return emptyList()
            val array = root as? JsonArray ?: return null
            return array.mapNotNull { (it as? JsonObject)?.let(::parse) }.distinctBy { it.id }.sorted()
                .takeIf { it.isNotEmpty() || array.isEmpty() }
        }

        private fun parse(o: JsonObject): PendingTrip? {
            fun text(key: String) = (o[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content?.trim().orEmpty()
            val id = text("tripID").ifEmpty { return null }
            return PendingTrip(
                id = id,
                // Solo `true` lo habilita: ante la duda, en gris.
                enabled = text("enabled").equals("true", ignoreCase = true),
                isFree = text("operationType") == "free",
                plate = text("plate"),
                origin = text("origin"),
                destination = text("destination"),
                // Acepta `Z` y también un huso (`+00:00`, `-03:00`).
                scheduledAt = runCatching { OffsetDateTime.parse(text("scheduledAt")).toInstant().toEpochMilli() }.getOrNull()
            )
        }

        /** Primero los autorizados; después, por fecha. */
        internal fun List<PendingTrip>.sorted(): List<PendingTrip> =
            sortedWith(compareByDescending<PendingTrip> { it.enabled }.thenBy { it.scheduledAt ?: Long.MAX_VALUE })
    }
}
