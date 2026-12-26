package io.github.jonassjoh.kronaby.core

import io.github.jonassjoh.kronaby.core.connection.GattStatusException
import io.github.jonassjoh.kronaby.core.connection.SessionState
import io.github.jonassjoh.kronaby.core.connection.WatchSession
import io.github.jonassjoh.kronaby.core.connection.WatchTransport
import io.github.jonassjoh.kronaby.core.protocol.AlertSlots
import io.github.jonassjoh.kronaby.core.protocol.MessagePack
import io.github.jonassjoh.kronaby.core.protocol.WatchCommand
import io.github.jonassjoh.kronaby.core.protocol.WatchProtocol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WatchProtocolTest {
    @Test
    fun alertSlotsCarryAlarmStillnessStepGoalAndOptionallyThePhoneOutOfRange() {
        assertEquals(mapOf(51L to listOf(2L, 4L, 1L)), MessagePack.decode(WatchProtocol.alertAssign(51, false)))
        assertEquals(mapOf(51L to listOf(2L, 20L, 1L)), MessagePack.decode(WatchProtocol.alertAssign(51, true)))
        assertEquals(
            mapOf(51L to listOf(2L, 20L, 0L)),
            MessagePack.decode(WatchProtocol.alertAssign(51, true, alarm = false)),
        )
    }

    @Test
    fun alertSlotsCanBeMovedAndShared() {
        val slots = AlertSlots(getMoving = 3, stepGoal = 3, phoneOutOfRange = 1, alarm = 2)
        assertEquals(
            mapOf(51L to listOf(16L, 1L, 6L)),
            MessagePack.decode(WatchProtocol.alertAssign(51, true, slots = slots)),
        )
        assertEquals(
            mapOf(51L to listOf(0L, 0L, 6L)),
            MessagePack.decode(WatchProtocol.alertAssign(51, false, alarm = false, slots = slots)),
        )
        assertFailsWith<IllegalArgumentException> { AlertSlots(phoneOutOfRange = 4) }
        assertFailsWith<IllegalArgumentException> { AlertSlots(alarm = 0) }
    }

    @Test
    fun feedbackPulseSpacingIsEncodedInOneFirmwarePattern() {
        assertEquals(
            mapOf(201L to listOf(150L, 100L, 150L)),
            MessagePack.decode(WatchProtocol.feedbackVibrations(201, 2)),
        )
        assertEquals(mapOf(72L to listOf(150L)), MessagePack.decode(WatchProtocol.feedbackVibrations(72, 1)))
        val payload = MessagePack.decode(WatchProtocol.feedbackVibrations(81, 5)) as Map<*, *>
        assertEquals(listOf(150L, 100L, 150L, 100L, 150L, 100L, 150L, 100L, 150L), payload[81L])
        assertEquals(400L, WatchProtocol.feedbackDurationMillis(2))

        // The longest pattern, pauses included, fills the 17-entry vibrator_start limit exactly.
        val longest = MessagePack.decode(WatchProtocol.feedbackVibrations(81, 9)) as Map<*, *>
        assertEquals(List(17) { if (it % 2 == 0) 150L else 100L }, longest[81L])
        assertEquals(2150L, WatchProtocol.feedbackDurationMillis(9))
        assertFails { WatchProtocol.feedbackVibrations(72, 0) }
        assertFails { WatchProtocol.feedbackVibrations(72, 10) }
    }

    @Test
    fun morePulsesThanOnePatternHoldsAreSplitInTwo() {
        assertEquals(listOf(9), WatchProtocol.pulseGroups(9))
        assertEquals(listOf(5, 5), WatchProtocol.pulseGroups(10))
        assertEquals(listOf(6, 5), WatchProtocol.pulseGroups(11))
        assertEquals(listOf(6, 6), WatchProtocol.pulseGroups(12))
        assertFails { WatchProtocol.pulseGroups(19) }
    }

    @Test
    fun capturedStartAndBootstrapPackets() {
        assertContentEquals(hex("92 00 d2 00 00 00 02"), WatchProtocol.mapRequest(2))
        assertContentEquals(hex("81 48 91 cc 96"), WatchProtocol.vibration(72))
        assertContentEquals(hex("81 cc c8 91 cc 96"), WatchProtocol.vibration(200))
        assertContentEquals(hex("81 cd ff ff 91 cc 96"), WatchProtocol.vibration(65535))
        assertEquals(listOf(0L, 2L), MessagePack.decode(WatchProtocol.mapRequest(2)))
    }

    @Test
    fun libraryEncodingPreservesBootstrapPagesAndOrdinaryValues() {
        for (page in 0 until WatchProtocol.COMMAND_MAP_PAGE_LIMIT) {
            val bytes = WatchProtocol.mapRequest(page)
            assertEquals(7, bytes.size)
            assertEquals(0xd2.toByte(), bytes[2])
            assertEquals(listOf(0L, page.toLong()), MessagePack.decode(bytes))
        }
        val values = mapOf(200 to listOf(true, null, "future", -1))
        assertEquals(mapOf(200L to listOf(true, null, "future", -1L)), MessagePack.decode(MessagePack.encode(values)))
    }

    @Test
    fun stopPayloadIsIntegerZeroFromStaticEvidence() {
        assertContentEquals(hex("81 47 00"), WatchProtocol.stopVibration(71))
        assertEquals(mapOf(201L to 0L), MessagePack.decode(WatchProtocol.stopVibration(201)))
        assertFails { WatchProtocol.vibration(-1) }
        assertFails { WatchProtocol.mapRequest(16) }
    }

    @Test
    fun capturedMapEncodingAndNilTerminator() {
        assertEquals(mapOf(71 to "vibrator_end", 72 to "vibrator_start"), WatchProtocol.commandPage(capturedPage))
        assertEquals(emptyMap(), WatchProtocol.commandPage(hex("81 00 c0")))
        assertFails { WatchProtocol.commandPage(hex("81 01 c0")) }
        assertFails { WatchProtocol.commandPage(hex("81 00 01")) }
    }

    @Test
    fun malformedPacketsAreRejected() {
        for (packet in listOf("81", "91", "a5 61", "c0 c0", "df ff ff ff ff", "81 00 82 01 a1 61 01 a1 62")) {
            assertFails(packet) { MessagePack.decode(hex(packet)) }
        }
        assertFails { MessagePack.decode(ByteArray(40) { 0x91.toByte() }) }
        assertFailsWith<IllegalArgumentException> { MessagePack.decode(hex("a1 ff")) }
        assertFailsWith<IllegalArgumentException> { MessagePack.decodeLenient(hex("81 01 a2 c3 28")) }
    }

    @Test
    fun sessionDiscoversIdsAndDoesNotWriteSettingsOnConnect() = runTest {
        val transport = FakeTransport(mutableListOf(capturedPage, hex("81 00 c0")))
        val session = WatchSession(transport) {}
        session.connect()
        assertEquals(SessionState.READY, session.state.value)
        assertEquals(2, transport.writes.size)
        assertTrue(session.hasCommand(WatchCommand.VIBRATOR_START))
        assertFalse(session.hasCommand(WatchCommand.BUTTON))

        session.vibrate()
        assertContentEquals(hex("81 48 91 cc 96"), transport.writes.last())
        session.disconnect()
        assertEquals(SessionState.DISCONNECTED, session.state.value)
        assertTrue(session.commands.isEmpty())
        assertFailsWith<IllegalStateException> { session.vibrate() }
    }

    @Test
    fun interruptedCommandMapReadsAreRetried() = runTest {
        val transport = FakeTransport(mutableListOf(capturedPage, hex("81 00 c0")))
        transport.failedReads = 2
        val logs = mutableListOf<String>()
        val session = WatchSession(transport) { logs += it }
        session.connect()

        assertEquals(SessionState.READY, session.state.value)
        assertEquals(4, transport.writes.size)
        assertEquals(2, logs.count { it.contains("retrying") })
    }

    @Test
    fun commandMapGivesUpAfterThreeInterruptedReads() = runTest {
        val transport = FakeTransport(mutableListOf(capturedPage, hex("81 00 c0")))
        transport.failedReads = 3
        val session = WatchSession(transport) {}

        assertFailsWith<GattStatusException> { session.connect() }
        assertEquals(3, transport.writes.size)
        assertEquals(SessionState.DISCONNECTED, session.state.value)
    }

    @Test
    fun aCommandMapThatIsNotReadInTimeFailsTheConnectionWithAnError() = runTest {
        val transport = FakeTransport(mutableListOf(capturedPage, hex("81 00 c0")))
        transport.stallReads = true
        val session = WatchSession(transport) {}

        val failure = assertFailsWith<IllegalStateException> { session.connect() }
        // A cancellation would end the attempt without a message to the user.
        assertFalse(failure is CancellationException)
        assertEquals("Command map not read within 120 s", failure.message)
        assertEquals(SessionState.DISCONNECTED, session.state.value)
        assertFalse(transport.isConnected)
    }

    @Test
    fun mapCannotSilentlyChangeAnId() = runTest {
        val transport = FakeTransport(mutableListOf(hex("81 00 81 01 a1 61"), hex("81 00 81 01 a1 62")))
        val session = WatchSession(transport) {}
        assertFailsWith<IllegalArgumentException> { session.connect() }
        assertFalse(transport.isConnected)
        assertEquals(SessionState.DISCONNECTED, session.state.value)
    }

    @Test
    fun typedCommandsUseDiscoveredIdsAndPreserveUnknownNames() = runTest {
        val page = hex(
            "81 00 82 cc c8 ae 76 69 62 72 61 74 6f 72 5f 73 74 61 72 74 " +
                "cc c9 a6 66 75 74 75 72 65",
        )
        val transport = FakeTransport(mutableListOf(page, hex("81 00 c0")))
        val session = WatchSession(transport) {}
        session.connect()

        assertTrue(session.hasCommand(WatchCommand.VIBRATOR_START))
        assertEquals("future", session.commands[201])
        session.vibrate()
        assertContentEquals(hex("81 cc c8 91 cc 96"), transport.writes.last())
    }

    @Test
    fun emptyMapFailsButRepeatedNonemptyPageTerminates() = runTest {
        val empty = WatchSession(FakeTransport(mutableListOf(hex("81 00 c0")))) {}
        assertFailsWith<IllegalArgumentException> { empty.connect() }

        val repeated = WatchSession(FakeTransport(mutableListOf(capturedPage, capturedPage))) {}
        repeated.connect()
        assertEquals(2, repeated.commands.size)
    }

    @Test
    fun failedVibrationIsNeverRetried() = runTest {
        val transport = FakeTransport(mutableListOf(capturedPage, hex("81 00 c0")))
        val session = WatchSession(transport) {}
        session.connect()
        transport.failWrites = true
        assertFailsWith<IllegalStateException> { session.vibrate() }
        assertEquals(3, transport.writes.size)
        assertEquals(SessionState.READY, session.state.value)
    }

    @Test
    fun aCommandThatEndsWithTheLinkClosedEndsTheSession() = runTest {
        val transport = FakeTransport(mutableListOf(capturedPage, hex("81 00 c0")))
        val logs = mutableListOf<String>()
        val session = WatchSession(transport, logs::add)
        session.connect()
        transport.timeOutWrites = true

        // Optional feedback ignores a failed write; the session must not stay ready over the closed link.
        runCatching { session.vibrate() }
        assertEquals(SessionState.DISCONNECTED, session.state.value)
        assertTrue(session.commands.isEmpty())
        assertEquals(listOf("Link closed during vibrator_start; session ended"), logs.filter { "Link closed" in it })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aCommandCancelledHalfWayEndsTheSession() = runTest {
        val transport = FakeTransport(mutableListOf(capturedPage, hex("81 00 c0")))
        val session = WatchSession(transport) {}
        session.connect()
        transport.writeGate = CompletableDeferred()

        val write = launch { session.vibrate() }
        runCurrent()
        write.cancelAndJoin()
        assertFalse(transport.isConnected)
        assertEquals(SessionState.DISCONNECTED, session.state.value)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun anIntendedDisconnectDuringACommandIsNotTakenForAClosedLink() = runTest {
        val transport = FakeTransport(mutableListOf(capturedPage, hex("81 00 c0")))
        val logs = mutableListOf<String>()
        val session = WatchSession(transport, logs::add)
        session.connect()
        var disconnects = 0
        session.onBatteryChanged = { disconnects++ }
        transport.writeGate = CompletableDeferred()

        // Unconfined like the app's main dispatcher: the failed write resumes its caller inside close().
        val write = async(UnconfinedTestDispatcher(testScheduler)) { runCatching { session.vibrate() } }
        session.disconnect()
        assertTrue(write.await().isFailure)
        assertEquals(SessionState.DISCONNECTED, session.state.value)
        assertEquals(1, disconnects)
        assertFalse(logs.any { "Link closed" in it })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aLinkLostDuringACommandEndsTheSessionWhenThatCommandFails() = runTest {
        val transport = FakeTransport(mutableListOf(capturedPage, hex("81 00 c0")))
        val session = WatchSession(transport) {}
        session.connect()
        transport.writeGate = CompletableDeferred()
        val write = async(UnconfinedTestDispatcher(testScheduler)) { runCatching { session.vibrate() } }

        // The app counts a loss only against a ready session, so it has to look before the pending write fails.
        var readyWhenLost = false
        transport.loseLink("Disconnected (status 8)") { readyWhenLost = session.state.value == SessionState.READY }
        assertTrue(readyWhenLost)
        assertEquals("Disconnected (status 8)", write.await().exceptionOrNull()?.message)
        assertEquals(SessionState.DISCONNECTED, session.state.value)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun concurrentFeatureCommandsAreSerialized() = runTest {
        val transport = FakeTransport(mutableListOf(capturedPage, hex("81 00 c0")))
        val session = WatchSession(transport) {}
        session.connect()
        val gate = CompletableDeferred<Unit>()
        transport.writeGate = gate

        val first = async { session.vibrate() }
        runCurrent()
        val second = async { session.stopVibration() }
        runCurrent()
        assertEquals(3, transport.writes.size)

        gate.complete(Unit)
        first.await()
        second.await()
        assertEquals(4, transport.writes.size)
        assertContentEquals(hex("81 47 00"), transport.writes.last())
    }

    @Test
    fun unknownEventsRemainDiagnosticAndDoNotDisconnect() = runTest {
        val transport = FakeTransport(mutableListOf(capturedPage, hex("81 00 c0")))
        val logs = mutableListOf<String>()
        val session = WatchSession(transport, logs::add)
        session.connect()
        session.onEvent(hex("81 18 16"))
        session.onEvent(hex("c1"))
        assertEquals(SessionState.READY, session.state.value)
        assertTrue(logs.any { it.contains("Event decoding unavailable") })
    }

    private class FakeTransport(private val pages: MutableList<ByteArray>) : WatchTransport {
        override var isConnected = false
        val writes = mutableListOf<ByteArray>()
        var failWrites = false
        var failedReads = 0
        var writeGate: CompletableDeferred<Unit>? = null
        var timeOutWrites = false
        var stallReads = false

        override suspend fun connect() {
            isConnected = true
        }

        override suspend fun readCommand(): ByteArray {
            if (failedReads > 0) {
                failedReads--
                throw GattStatusException("GATT read failed (status 7)")
            }
            if (stallReads) awaitCancellation()
            return pages.removeAt(0)
        }

        override suspend fun writeCommand(bytes: ByteArray) {
            check(isConnected)
            writes += bytes.copyOf()
            check(!failWrites) { "Injected write failure" }
            // Mirrors AndroidWatchTransport: a write that times out or is interrupted closes the link.
            if (timeOutWrites) {
                isConnected = false
                error("GATT write timed out")
            }
            try {
                writeGate?.await()
            } catch (interrupted: Throwable) {
                isConnected = false
                throw interrupted
            }
        }

        override fun close() {
            isConnected = false
            writeGate?.completeExceptionally(IllegalStateException("Disconnected by user or session cleanup"))
        }

        /** Mirrors AndroidWatchTransport on a loss reported by Bluetooth: the owner may look, then the write fails. */
        fun loseLink(reason: String, onLinkLost: () -> Unit) {
            onLinkLost()
            isConnected = false
            writeGate?.completeExceptionally(IllegalStateException(reason))
        }
    }

    private fun hex(value: String): ByteArray = value.split(' ').map { it.toInt(16).toByte() }.toByteArray()

    private val capturedPage = hex(
        "81 cd 00 00 de 00 02 47 ac 76 69 62 72 61 74 6f 72 5f 65 6e 64 " +
            "48 ae 76 69 62 72 61 74 6f 72 5f 73 74 61 72 74",
    )
}
