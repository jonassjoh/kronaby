package io.github.jonassjoh.kronaby.core

import io.github.jonassjoh.kronaby.core.activity.InvalidStepsResponse
import io.github.jonassjoh.kronaby.core.activity.StepGoal
import io.github.jonassjoh.kronaby.core.activity.StepsProtocol
import io.github.jonassjoh.kronaby.core.activity.WatchSteps
import io.github.jonassjoh.kronaby.core.connection.WatchSession
import io.github.jonassjoh.kronaby.core.connection.WatchTransport
import io.github.jonassjoh.kronaby.core.protocol.MessagePack
import io.github.jonassjoh.kronaby.core.protocol.WatchCommand
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class WatchStepsTest {
    @Test
    fun packetsUseDiscoveredIdsAndScalarGoal() {
        assertEquals(listOf(345L, 0L), MessagePack.decode(StepsProtocol.today(345)))
        assertEquals(listOf(345L, 7L), MessagePack.decode(StepsProtocol.day(345, 7)))
        assertFailsWith<IllegalArgumentException> { StepsProtocol.day(345, -1) }
        assertFailsWith<IllegalArgumentException> { StepsProtocol.day(345, 8) }
        assertEquals(mapOf(612L to 12_000L), MessagePack.decode(StepsProtocol.target(612, 12_000)))
        assertFailsWith<IllegalArgumentException> { StepsProtocol.today(-1) }
        for (invalid in listOf(0, 999, 1_001, 30_001, Int.MAX_VALUE)) {
            assertFalse(StepGoal.valid(invalid))
            assertFailsWith<IllegalArgumentException> { StepsProtocol.target(1, invalid) }
        }
        assertTrue(StepGoal.valid(1_000))
        assertTrue(StepGoal.valid(30_000))
    }

    @Test
    fun twoAndFourFieldResponsesUseFirstCountAndLastDay() {
        assertEquals(WatchSteps(1234, 27), StepsProtocol.decode(345, response(listOf(1234, 27))))
        assertEquals(WatchSteps(0, 1), StepsProtocol.decode(345, response(listOf(0, 10, 20, 1))))
        assertEquals(WatchSteps(Int.MAX_VALUE, 31), StepsProtocol.decode(345, response(listOf(Int.MAX_VALUE, 31))))
    }

    @Test
    fun malformedResponsesCannotBecomeZeroOrOverflowedTotals() {
        val invalid = listOf(
            mapOf(344 to listOf(1, 27)), mapOf(345 to null), mapOf(345 to 1),
            mapOf(345 to listOf(1, 2, 27)), mapOf(345 to listOf(1, 0)), mapOf(345 to listOf(1, 32)),
            mapOf(345 to listOf(-1, 27)), mapOf(345 to listOf(1L + Int.MAX_VALUE, 27)),
            mapOf(345 to listOf("1", 27)), mapOf(345 to listOf(1, true, 0, 27)),
            mapOf(345 to listOf(1, 27), 346 to 1), listOf(1, 27),
        )
        invalid.forEach { value ->
            assertFailsWith<InvalidStepsResponse> { StepsProtocol.decode(345, MessagePack.encode(value)) }
        }
        assertFailsWith<InvalidStepsResponse> { StepsProtocol.decode(345, byteArrayOf(0xc1.toByte())) }
        assertFailsWith<InvalidStepsResponse> { StepsProtocol.decode(345, byteArrayOf(0xa1.toByte(), 0xff.toByte())) }
    }

    @Test
    fun queryAndDecodeAreSerializedWithWritesAndActivityPayloadIsNotLogged() = runTest {
        val transport = Transport()
        val logs = mutableListOf<String>()
        val session = WatchSession(transport, logs::add)
        session.connect()
        transport.gate = CompletableDeferred()
        val reading = async { session.query(WatchCommand.STEPS_DAY, StepsProtocol::today, StepsProtocol::decode) }
        runCurrent()
        val write = launch { session.send(WatchCommand.STEPS_TARGET) { StepsProtocol.target(it, 12_000) } }
        runCurrent()
        assertEquals(3, transport.writes.size)
        transport.gate?.complete(Unit)
        assertEquals(WatchSteps(12345, 27), reading.await())
        write.join()
        assertEquals(listOf(345L, 0L), MessagePack.decode(transport.writes[2]))
        assertEquals(mapOf(612L to 12_000L), MessagePack.decode(transport.writes[3]))
        assertFalse(logs.any { "12345" in it || response(listOf(12345, 27)).contentToString() in it })
        session.disconnect()
        assertFailsWith<IllegalStateException> {
            session.query(WatchCommand.STEPS_DAY, StepsProtocol::today, StepsProtocol::decode)
        }
    }

    @Test
    fun stepEventsReachTheListenerWithoutTheirCountInTheLog() = runTest {
        val logs = mutableListOf<String>()
        val session = WatchSession(Transport(), logs::add)
        val counts = mutableListOf<Long>()
        session.onStepsEvent = counts::add
        session.connect()
        logs.clear()
        val event = MessagePack.encode(mapOf(77 to listOf(12345, 0)))

        session.onEvent(event)
        assertEquals(listOf(12345L), counts)
        assertEquals(listOf("RX event: steps_now, ${event.size} bytes; payload omitted"), logs)

        // Any other event keeps its raw bytes and decoded form for diagnostics.
        session.onEvent(MessagePack.encode(mapOf(9 to 1)))
        assertEquals(listOf("RX event: 81 09 01", "Event: {9=1}"), logs.drop(1))
    }

    private class Transport : WatchTransport {
        override var isConnected = false
        val writes = mutableListOf<ByteArray>()
        var gate: CompletableDeferred<Unit>? = null
        var reads = 0
        override suspend fun connect() {
            isConnected = true
        }
        override suspend fun writeCommand(bytes: ByteArray) {
            writes += bytes
        }
        override suspend fun readCommand(): ByteArray = when (reads++) {
            0 -> MessagePack.encode(mapOf(0 to mapOf(345 to "steps_day", 612 to "steps_target", 77 to "steps_now")))

            1 -> MessagePack.encode(mapOf(0 to null))

            else -> {
                gate?.await()
                response(listOf(12345, 27))
            }
        }
        override fun close() {
            isConnected = false
        }
    }

    companion object {
        private fun response(values: List<Int>): ByteArray = MessagePack.encode(mapOf(345 to values))
    }
}
