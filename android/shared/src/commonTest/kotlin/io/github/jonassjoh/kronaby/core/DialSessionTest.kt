package io.github.jonassjoh.kronaby.core

import io.github.jonassjoh.kronaby.core.compatibility.DeviceInformation
import io.github.jonassjoh.kronaby.core.compatibility.WatchProfile
import io.github.jonassjoh.kronaby.core.connection.SessionState
import io.github.jonassjoh.kronaby.core.connection.WatchSession
import io.github.jonassjoh.kronaby.core.connection.WatchTransport
import io.github.jonassjoh.kronaby.core.dial.DialCapabilities
import io.github.jonassjoh.kronaby.core.dial.UvDialScale
import io.github.jonassjoh.kronaby.core.protocol.MessagePack
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class DialSessionTest {
    @Test
    fun liveCapabilitiesUseDiscoveredIdAndConnectionDoesNotConfigureDials() = runTest {
        val transport =
            Transport(MessagePack.encode(mapOf(222 to mapOf(1 to listOf(listOf(720, 360)), 4 to true, 37 to true))))
        val session = WatchSession(transport) {}
        session.connect()
        assertEquals(
            DialCapabilities(1, true, true, uvScales = mapOf(0 to UvDialScale.TWELVE), handCounts = listOf(2)),
            session.dialCapabilities,
        )
        assertEquals(WatchProfile.CAPABILITIES_DIALS_READ, session.compatibility?.profile)
        assertEquals(listOf(222L, emptyList<Any>()), MessagePack.decode(transport.writes.last()))
        assertEquals(3, transport.writes.size)
        session.disconnect()
        assertEquals(DialCapabilities(), session.dialCapabilities)
    }

    @Test
    fun malformedCapabilitiesLeaveConnectionReadyWithoutGuessingLayout() = runTest {
        val transport = Transport(MessagePack.encode(mapOf(222 to mapOf(1 to listOf(listOf(0))))))
        val session = WatchSession(transport) {}
        session.connect()
        assertEquals(SessionState.READY, session.state.value)
        assertEquals(DialCapabilities(), session.dialCapabilities)
    }

    @Test
    fun capabilitiesWithATextThatIsNotUtf8LeaveConnectionReady() = runTest {
        // {222: {1: <one-byte string ff>}}
        val reply = listOf(0x81, 0xcc, 0xde, 0x81, 0x01, 0xa1, 0xff).map { it.toByte() }.toByteArray()
        val session = WatchSession(Transport(reply)) {}
        session.connect()
        assertEquals(SessionState.READY, session.state.value)
        assertEquals(DialCapabilities(), session.dialCapabilities)
    }

    @Test
    fun capabilityTransportFailureDisconnectsWithoutRetry() = runTest {
        val transport = Transport(null)
        val session = WatchSession(transport) {}
        assertFailsWith<IllegalStateException> { session.connect() }
        assertEquals(SessionState.DISCONNECTED, session.state.value)
        assertEquals(3, transport.writes.size)
    }

    private class Transport(capabilities: ByteArray?) : WatchTransport {
        override val deviceInformation = DeviceInformation()
        override var isConnected = false
        val writes = mutableListOf<ByteArray>()
        private val responses = ArrayDeque(
            listOfNotNull(
                MessagePack.encode(mapOf(0 to mapOf(222 to "cap"))),
                MessagePack.encode(mapOf(0 to null)),
                capabilities,
            ),
        )
        override suspend fun connect() {
            isConnected = true
        }
        override suspend fun writeCommand(bytes: ByteArray) {
            writes += bytes
        }
        override suspend fun readCommand(): ByteArray {
            check(responses.isNotEmpty()) { "Injected read failure" }
            return responses.removeFirst()
        }
        override fun close() {
            isConnected = false
        }
    }
}
