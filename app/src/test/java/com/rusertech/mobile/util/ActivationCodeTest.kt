package com.rusertech.mobile.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ActivationCodeTest {
    private val code = "0e0a0b0c-1d2e-7f30-8a41-b52c63d74e85"

    @Test
    fun `rescata el codigo de un mensaje pegado`() {
        assertEquals(code, ActivationCode.extract("Tu código de activación es: ${code.uppercase()}. Saludos"))
    }

    @Test
    fun `codigo valido e invalido`() {
        assertTrue(ActivationCode.isValid(code))
        assertFalse(ActivationCode.isValid(code.dropLast(1)))
        assertNull(ActivationCode.errorOrNull(code.take(10)))
        assertNotNull(ActivationCode.errorOrNull("0e0a0b0c-1d2e-7f30-8a41-b52c63d74ezz"))
    }

    @Test
    fun `tipeado se limpia y se corta en 36`() {
        assertEquals("0e0a 0b".filter { it != ' ' }, ActivationCode.extract("0e0a 0b"))
        assertEquals(36, ActivationCode.extract("a".repeat(50)).length)
    }
}
