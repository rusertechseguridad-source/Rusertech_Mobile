package com.rusertech.mobile.util

/**
 * CUIT de la empresa (Argentina): 11 dígitos con dígito verificador módulo 11,
 * la misma regla que valida la API. Acepta guiones, puntos y espacios.
 */
object CuitValidator {
    private val WEIGHTS = intArrayOf(5, 4, 3, 2, 7, 6, 5, 4, 3, 2)

    fun normalize(input: String): String = input.filter { it.isDigit() }

    fun isValid(input: String): Boolean {
        val d = normalize(input)
        if (d.length != 11) return false
        val sum = WEIGHTS.indices.sumOf { (d[it] - '0') * WEIGHTS[it] }
        val check = when (val r = 11 - sum % 11) { 11 -> 0; 10 -> return false; else -> r }
        return check == d[10] - '0'
    }

    fun errorOrNull(input: String): String? {
        val d = normalize(input)
        return when {
            d.isEmpty() -> "El CUIT es obligatorio"
            d.length != 11 -> "El CUIT tiene 11 dígitos"
            !isValid(d) -> "CUIT inválido, revisalo"
            else -> null
        }
    }
}
