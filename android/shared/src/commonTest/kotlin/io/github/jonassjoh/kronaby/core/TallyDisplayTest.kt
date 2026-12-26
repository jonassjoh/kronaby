package io.github.jonassjoh.kronaby.core

import io.github.jonassjoh.kronaby.core.actions.FeatureRegistry
import io.github.jonassjoh.kronaby.core.actions.TallyCounter
import io.github.jonassjoh.kronaby.core.actions.TallyCounterFeature
import io.github.jonassjoh.kronaby.core.actions.WatchAction
import io.github.jonassjoh.kronaby.core.compatibility.DeviceInformation
import io.github.jonassjoh.kronaby.core.connection.WatchSession
import io.github.jonassjoh.kronaby.core.connection.WatchTransport
import io.github.jonassjoh.kronaby.core.dial.DialWriter
import io.github.jonassjoh.kronaby.core.dial.HandAngles
import io.github.jonassjoh.kronaby.core.protocol.MessagePack
import io.github.jonassjoh.kronaby.core.protocol.WatchProtocol
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Tally hands go through the host's DialWriter; these check the wire packets it sends for the counter. */
class TallyDisplayTest {
    @Test
    fun displayUsesDiscoveredIdsAndDoesNotChangeOtherDialSlots() = runTest {
        val transport = Transport()
        val session = WatchSession(transport, {})
        val feature = TallyCounterFeature(session)
        val registry = FeatureRegistry(listOf(feature))
        session.connect()
        assertTrue(registry.availability(WatchAction.TALLY_COUNTER).available)
        transport.writes.clear()
        val writer = DialWriter(session) { 3 }
        writer.showMain(hands(TallyCounter(61, true)))
        writer.showMain(hands(TallyCounter(3599, true)))
        writer.returnToTime()
        assertEquals(
            listOf(
                mapOf(201L to listOf(6L, 6L)),
                mapOf(200L to listOf(3L)),
                mapOf(201L to listOf(354L, 354L)),
                mapOf(200L to listOf(5L)),
            ),
            transport.writes.map { MessagePack.decode(it) },
        )
    }

    @Test
    fun displayDoesNotRequireKnownModelOrFirmware() = runTest {
        for (information in listOf(
            DeviceInformation("another model", "another firmware"),
            DeviceInformation(null, null),
        )) {
            val transport = Transport(information)
            val session = WatchSession(transport, {})
            val feature = TallyCounterFeature(session)
            session.connect()
            transport.writes.clear()
            assertTrue(feature.availability().available)
            val writer = DialWriter(session) { 3 }
            writer.showMain(hands(TallyCounter(60, true)))
            writer.returnToTime()
            assertEquals(3, transport.writes.size)
        }
    }

    @Test
    fun missingEitherRequiredCommandPreventsDisplayWrites() = runTest {
        for (commands in listOf(mapOf(200 to "comp_def"), mapOf(201 to "remote_data"), mapOf(202 to "vbat"))) {
            val transport = Transport(commands = commands)
            val session = WatchSession(transport, {})
            val feature = TallyCounterFeature(session)
            session.connect()
            transport.writes.clear()
            assertFalse(feature.availability().available)
            assertEquals(
                setOf("comp_def", "remote_data") - commands.values.toSet(),
                feature.availability().missingCommands.map { it.wireName }.toSet(),
            )
            val writer = DialWriter(session) { 3 }
            assertFailsWith<IllegalStateException> { writer.showMain(hands(TallyCounter(active = true))) }
            // A press on a watch with only the legacy command ends in a restore: nothing to put back, no failure.
            if ("comp_def" !in commands.values) assertFalse(writer.returnToTime())
            assertEquals(0, transport.writes.size)
        }
    }

    @Test
    fun invalidAnglesAreRejected() {
        assertFailsWith<IllegalArgumentException> { WatchProtocol.remoteHandAngles(201, 360, 0) }
    }

    @Test
    fun failedEntryWriteIsNotRetriedOrFollowedByMoreSideEffects() = runTest {
        val transport = Transport()
        val session = WatchSession(transport, {})
        val writer = DialWriter(session) { 3 }
        session.connect()
        transport.writes.clear()
        transport.failAfterWrites = 2
        assertFailsWith<IllegalStateException> { writer.showMain(hands(TallyCounter(60, true))) }
        assertEquals(2, transport.writes.size)
        assertEquals(mapOf(200L to listOf(3L)), MessagePack.decode(transport.writes.last()))
    }

    private fun hands(counter: TallyCounter) = HandAngles(counter.hourDegrees, counter.minuteDegrees)

    private class Transport(
        override val deviceInformation: DeviceInformation = DeviceInformation("A1000-1600", "20180515.01"),
        commands: Map<Int, String> = mapOf(200 to "comp_def", 201 to "remote_data"),
    ) : WatchTransport {
        override var isConnected = false
        val writes = mutableListOf<ByteArray>()
        var failAfterWrites: Int? = null
        private val responses = ArrayDeque(
            listOf(
                MessagePack.encode(mapOf(0 to commands)),
                MessagePack.encode(mapOf(0 to null)),
            ),
        )
        override suspend fun connect() {
            isConnected = true
        }
        override suspend fun writeCommand(bytes: ByteArray) {
            writes += bytes
            check(writes.size != failAfterWrites) { "Injected write failure" }
        }
        override suspend fun readCommand(): ByteArray = responses.removeFirst()
        override fun close() {
            isConnected = false
        }
    }
}
