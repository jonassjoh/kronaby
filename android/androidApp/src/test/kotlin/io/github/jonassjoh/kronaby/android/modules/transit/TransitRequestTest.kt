package io.github.jonassjoh.kronaby.android.modules.transit

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class TransitRequestTest {
    private fun server(status: Int, body: String): HttpServer {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val bytes = body.toByteArray()
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
        return server
    }

    @Test
    fun aResponseIsReturnedAsText() = runTest {
        val server = server(200, "{\"journeys\":[]}")
        try {
            assertEquals("{\"journeys\":[]}", transitGet("http://127.0.0.1:${server.address.port}/"))
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun anErrorStatusAndAnOversizedResponseAreRefused() = runTest {
        val failing = server(503, "busy")
        val large = server(200, "x".repeat(64))
        try {
            assertFailsWith<IllegalStateException> { transitGet("http://127.0.0.1:${failing.address.port}/") }
            assertFailsWith<IllegalArgumentException> {
                transitGet("http://127.0.0.1:${large.address.port}/", maxBytes = 63)
            }
            assertEquals(64, transitGet("http://127.0.0.1:${large.address.port}/", maxBytes = 64).length)
        } finally {
            failing.stop(0)
            large.stop(0)
        }
    }

    @Test
    fun cancellingEndsARequestTheServerHasNotAnswered() = runTest {
        val arrived = CountDownLatch(1)
        val release = CountDownLatch(1)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            arrived.countDown()
            release.await(20, TimeUnit.SECONDS)
            exchange.close()
        }
        server.start()
        try {
            val url = "http://127.0.0.1:${server.address.port}/"
            // The service calls it the same way, from the IO dispatcher.
            val request = async { withContext(Dispatchers.IO) { transitGet(url) } }
            runCurrent()
            assertTrue(arrived.await(5, TimeUnit.SECONDS))
            val cancelledAt = System.nanoTime()
            request.cancel()
            assertFailsWith<CancellationException> { request.await() }

            // Well before the read timeout, which is what ended a request that could not be cancelled.
            assertTrue(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - cancelledAt) < 10)
            assertEquals(1, release.count)
        } finally {
            release.countDown()
            server.stop(0)
        }
    }
}
