package com.rusertech.mobile.data.remote

import com.rusertech.mobile.data.remote.interceptor.AuthInterceptor
import com.rusertech.mobile.di.NetworkModule
import io.mockk.every
import io.mockk.mockk
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowSystemClock
import java.net.InetAddress
import java.net.ServerSocket
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Consumo de datos: todos los pedidos van por la misma conexión mientras el
 * servidor la deje abierta. Abrir una nueva cuesta varios KB de TLS.
 */
@RunWith(RobolectricTestRunner::class)
class ConnectionReuseTest {
    private val connections = AtomicInteger()

    /** Servidor HTTP mínimo; con [close], corta después de cada respuesta. */
    private fun requests(count: Int, close: Boolean, idleMinutes: Long = 0): Int {
        connections.set(0)
        val auth = mockk<AuthInterceptor>()
        every { auth.intercept(any()) } answers { firstArg<Interceptor.Chain>().let { it.proceed(it.request()) } }
        ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).use { server ->
            thread(isDaemon = true) {
                runCatching {
                    while (true) {
                        val socket = server.accept()
                        connections.incrementAndGet()
                        thread(isDaemon = true) {
                            runCatching {
                                val input = socket.getInputStream().bufferedReader()
                                while (true) {
                                    var length = 0
                                    var line = input.readLine() ?: break
                                    while (line.isNotEmpty()) {
                                        if (line.startsWith("Content-Length:", true)) length = line.substringAfter(':').trim().toInt()
                                        line = input.readLine()
                                    }
                                    repeat(length) { input.read() }
                                    val header = if (close) "Connection: close\r\n" else ""
                                    socket.getOutputStream().write("HTTP/1.1 200 OK\r\n${header}Content-Length: 2\r\n\r\n{}".toByteArray())
                                    if (close) { socket.close(); break }
                                }
                            }
                        }
                    }
                }
            }
            val client = NetworkModule.provideOkHttp(auth)
            repeat(count) {
                client.newCall(Request.Builder().url("http://127.0.0.1:${server.localPort}/ingest").post("[]".toRequestBody()).build())
                    .execute().use { it.body!!.string() }
                ShadowSystemClock.advanceBy(Duration.ofMinutes(idleMinutes))
            }
        }
        return connections.get()
    }

    @Test fun requestsShareOneConnection() = assertEquals(1, requests(5, close = false))

    /** Tras dormir más de 5 minutos la red pudo descartarla: no se espera por una muerta. */
    @Test fun aLongSleepDropsTheOldOne() {
        assertEquals(1, requests(3, close = false, idleMinutes = 4))
        assertEquals(3, requests(3, close = false, idleMinutes = 6))
    }

    /** Si el servidor la corta, no hay forma de reutilizarla: una por pedido. */
    @Test fun aServerThatClosesForcesNewOnes() = assertEquals(3, requests(3, close = true))
}
