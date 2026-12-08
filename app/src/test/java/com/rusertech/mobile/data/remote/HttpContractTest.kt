package com.rusertech.mobile.data.remote

import com.rusertech.mobile.data.remote.api.HttpContract
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HttpContractTest {
    @Test
    fun `404 del contrato tiene el cuerpo de error JSON`() {
        assertTrue(HttpContract.isContract404(404, """{"error":"not_found","message":"No existe"}"""))
        assertTrue(HttpContract.isContract404(404, """{"error":"not_found","reason":"other_device"}"""))
    }

    @Test
    fun `404 de ruta inexistente no cuenta`() {
        assertFalse(HttpContract.isContract404(404, null))
        assertFalse(HttpContract.isContract404(404, ""))
        assertFalse(HttpContract.isContract404(404, "<html>Not Found</html>"))
        assertFalse(HttpContract.isContract404(404, "{}"))
        assertFalse(HttpContract.isContract404(404, """{"message":"Cannot POST /code"}"""))
        assertFalse(HttpContract.isContract404(409, """{"error":"not_found"}"""))
        // 404 genéricos de frameworks (NestJS, Spring Boot) por ruta inexistente.
        assertFalse(HttpContract.isContract404(404, """{"statusCode":404,"message":"Cannot POST /code","error":"Not Found"}"""))
        assertFalse(HttpContract.isContract404(404, """{"status":404,"error":"Not Found","path":"/code"}"""))
        assertFalse(HttpContract.isContract404(404, """{"reason":"other_device"}"""))
    }
}
