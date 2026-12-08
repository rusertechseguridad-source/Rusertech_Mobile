package com.rusertech.mobile.util

/**
 * Código de activación que el operador le pasa al conductor: un UUID
 * (8-4-4-4-12 caracteres hexadecimales). Se pega desde un mensaje, así que
 * se rescata del texto que lo rodee.
 */
object ActivationCode {
    const val LENGTH = 36
    private val UUID = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")

    /** Lo que queda en el campo: el UUID si aparece en el texto, si no lo tipeado. */
    fun extract(input: String): String {
        UUID.find(input)?.let { return it.value.lowercase() }
        return input.filter { it.isLetterOrDigit() || it == '-' }.lowercase().take(LENGTH)
    }

    fun isValid(code: String): Boolean = UUID.matches(code)

    fun errorOrNull(code: String): String? = when {
        code.isEmpty() || isValid(code) -> null
        code.any { it !in "0123456789abcdef-" } -> "El código lleva solo números, letras de la a a la f y guiones"
        code.length >= LENGTH -> "El código no tiene el formato correcto"
        else -> null
    }
}
