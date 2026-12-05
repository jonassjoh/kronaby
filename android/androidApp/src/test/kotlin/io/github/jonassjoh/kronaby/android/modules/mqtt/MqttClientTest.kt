package io.github.jonassjoh.kronaby.android.modules.mqtt

import io.github.jonassjoh.kronaby.core.mqtt.MqttOutcome
import io.github.jonassjoh.kronaby.core.mqtt.MqttPackets
import io.github.jonassjoh.kronaby.core.mqtt.MqttQos
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class MqttClientTest {
    private val request = MqttRequest(
        host = "127.0.0.1",
        clientId = "kronaby-test",
        topic = "kronaby/button",
        payload = "pressed",
    )

    @Test
    fun qos0PublishSendsConnectPublishAndDisconnect() = runBlocking {
        FakeBroker().use { broker ->
            val outcome = SocketMqttClient().publish(request.copy(port = broker.port, retain = true))

            assertEquals(MqttOutcome.PUBLISHED, outcome)
            val packets = broker.received()
            assertEquals(3, packets.size)
            assertContentEquals(MqttPackets.connect("kronaby-test"), packets[0])
            assertContentEquals(
                MqttPackets.publish("kronaby/button", "pressed".toByteArray(), MqttQos.AT_MOST_ONCE, retain = true),
                packets[1],
            )
            assertContentEquals(byteArrayOf(0xE0.toByte(), 0), packets[2])
        }
    }

    @Test
    fun qos1PublishWithCredentialsWaitsForPuback() = runBlocking {
        FakeBroker().use { broker ->
            val outcome = SocketMqttClient().publish(
                request.copy(
                    port = broker.port,
                    username = "user",
                    password = "secret",
                    qos = MqttQos.AT_LEAST_ONCE,
                ),
            )

            assertEquals(MqttOutcome.PUBLISHED, outcome)
            val packets = broker.received()
            assertContentEquals(MqttPackets.connect("kronaby-test", "user", "secret"), packets[0])
            val publish = packets[1]
            assertEquals(0x32, publish[0].toInt())
            // Topic (2 + 14 bytes) after the 2-byte header, then packet identifier 1.
            assertContentEquals(byteArrayOf(0, 1), publish.copyOfRange(18, 20))
            assertEquals("pressed", publish.copyOfRange(20, publish.size).toString(Charsets.UTF_8))
            assertEquals(3, packets.size)
        }
    }

    @Test
    fun refusalCodesBecomeShortOutcomesWithoutPublishing() = runBlocking {
        val expected = mapOf(
            4 to MqttOutcome.BAD_CREDENTIALS,
            5 to MqttOutcome.NOT_AUTHORIZED,
            2 to MqttOutcome.IDENTIFIER_REJECTED,
            3 to MqttOutcome.BROKER_UNAVAILABLE,
        )
        for ((code, outcome) in expected) {
            FakeBroker(connackCode = code).use { broker ->
                assertEquals(outcome, SocketMqttClient().publish(request.copy(port = broker.port)))
                assertEquals(1, broker.received().size)
            }
        }
    }

    @Test
    fun malformedReplyIsAProtocolError() = runBlocking {
        FakeBroker(connack = byteArrayOf(0x20, 3, 0, 0, 0)).use { broker ->
            assertEquals(MqttOutcome.PROTOCOL_ERROR, SocketMqttClient().publish(request.copy(port = broker.port)))
        }
    }

    @Test
    fun silentBrokerTimesOutAndRefusedPortFailsToConnect() = runBlocking {
        FakeBroker(silent = true).use { broker ->
            val started = System.nanoTime()
            val outcome = SocketMqttClient(readTimeoutMillis = 300).publish(request.copy(port = broker.port))
            assertEquals(MqttOutcome.TIMEOUT, outcome)
            assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 5_000)
        }
        FakeBroker(silent = true).use { broker ->
            val outcome = SocketMqttClient(totalTimeoutMillis = 300).publish(request.copy(port = broker.port))
            assertEquals(MqttOutcome.TIMEOUT, outcome)
        }

        val closedPort = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
        assertEquals(MqttOutcome.CONNECTION_FAILED, SocketMqttClient().publish(request.copy(port = closedPort)))
    }

    @Test
    fun cancellationClosesTheConnectionPromptly() = runBlocking {
        FakeBroker(silent = true).use { broker ->
            val call = async(Dispatchers.Default) { SocketMqttClient().publish(request.copy(port = broker.port)) }
            assertTrue(broker.connected.await(5, TimeUnit.SECONDS))
            val started = System.nanoTime()
            call.cancel()
            assertFailsWith<CancellationException> { call.await() }
            withContext(Dispatchers.IO) { assertTrue(broker.closed.await(5, TimeUnit.SECONDS)) }
            assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 5_000)
        }
    }

    @Test
    fun invalidRequestsAndCredentialsStayOutOfStrings() = runBlocking {
        assertFailsWith<IllegalArgumentException> { SocketMqttClient().publish(request.copy(topic = "a/#")) }
        val secret = request.copy(username = "user", password = "secret")
        assertTrue("secret" !in secret.toString())
        assertTrue("secret" !in MqttSettings(secret).toString())
    }

    /** Accepts one connection, records whole packets and answers CONNACK/PUBACK like a broker. */
    private class FakeBroker(
        private val connackCode: Int = 0,
        private val connack: ByteArray = byteArrayOf(0x20, 2, 0, connackCode.toByte()),
        private val silent: Boolean = false,
    ) : AutoCloseable {
        private val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        private val packets = mutableListOf<ByteArray>()
        private val done = CountDownLatch(1)
        val connected = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val port: Int get() = server.localPort

        private val worker = thread(isDaemon = true) {
            try {
                server.accept().use { serve(it) }
            } catch (_: Exception) {
            } finally {
                closed.countDown()
                done.countDown()
            }
        }

        private fun serve(socket: Socket) {
            connected.countDown()
            val input = socket.getInputStream()
            val output = socket.getOutputStream()
            if (silent) {
                // Wait until the client gives up and closes its side.
                input.readAllBytes()
                return
            }
            while (true) {
                val packet = readPacket(input) ?: return
                synchronized(packets) { packets += packet }
                when (packet[0].toInt() and 0xF0) {
                    0x10 -> output.write(connack)

                    0x30 -> if (packet[0].toInt() and 0x06 == 0x02) {
                        val topicLength = ((packet[2].toInt() and 0xFF) shl 8) or (packet[3].toInt() and 0xFF)
                        val id = packet.copyOfRange(4 + topicLength, 6 + topicLength)
                        output.write(byteArrayOf(0x40, 2) + id)
                    }

                    0xE0 -> return
                }
                output.flush()
            }
        }

        private fun readPacket(input: InputStream): ByteArray? {
            val header = input.read()
            if (header < 0) return null
            val bytes = ByteArrayOutputStream().apply { write(header) }
            val length = MqttPackets.decodeRemainingLength { input.read().also { bytes.write(it) } }
            bytes.write(input.readNBytes(length))
            return bytes.toByteArray()
        }

        fun received(): List<ByteArray> {
            done.await(5, TimeUnit.SECONDS)
            return synchronized(packets) { packets.toList() }
        }

        override fun close() {
            server.close()
            worker.join(5_000)
        }
    }
}
