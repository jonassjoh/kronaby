package io.github.jonassjoh.kronaby.core

import io.github.jonassjoh.kronaby.core.connection.WatchCommandClient
import io.github.jonassjoh.kronaby.core.dial.DialAccess
import io.github.jonassjoh.kronaby.core.dial.DialWriter
import io.github.jonassjoh.kronaby.core.dial.HandAngles
import io.github.jonassjoh.kronaby.core.dial.displayWrite
import io.github.jonassjoh.kronaby.core.protocol.MessagePack
import io.github.jonassjoh.kronaby.core.protocol.WatchCommand
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DialWriterTest {
    private val threeHands = listOf(HandAngles(0, 0), HandAngles(50, 60), HandAngles(300, 300))

    @Test
    fun defaultDialsUseDiscoveredIdsWithoutWritingButtonsOrFourthRemoteSlot() = runTest {
        val watch = Watch()
        assertTrue(DialWriter(watch) { 3 }.show(listOf(5, 10, 36), threeHands, null))
        assertEquals<List<Any?>>(
            listOf(
                mapOf(201L to listOf(0L, 0L, 50L, 60L, 300L, 300L)),
                mapOf(200L to listOf(5L, 10L, 36L)),
            ),
            watch.packets,
        )
        assertEquals(listOf(WatchCommand.REMOTE_DATA, WatchCommand.DEFAULT_COMPLICATIONS), watch.commands)
    }

    @Test
    fun nativeWorldTimeUsesForwardOffsetAndMainOnlyDoesNotReplaceSubdials() = runTest {
        val watch = Watch()
        DialWriter(watch) { 3 }.show(listOf(1), null, 19 to 0)
        assertEquals<List<Any?>>(listOf(mapOf(202L to listOf(19L, 0L)), mapOf(200L to listOf(1L))), watch.packets)
    }

    @Test
    fun failedRemoteWriteIsNotRetriedAndDoesNotActivateIncompleteDisplay() = runTest {
        val watch = Watch(fail = true)
        assertFailsWith<IllegalStateException> {
            DialWriter(watch) { 3 }.show(listOf(3), listOf(HandAngles(50, 50)), null)
        }
        assertEquals(listOf(WatchCommand.REMOTE_DATA), watch.commands)
    }

    @Test
    fun aFailedDisplayWriteEndsTheConnectionAndIsReportedInsteadOfThrown() = runTest {
        var failures = 0
        val failing = DialWriter(Watch(fail = true)) { 3 }
        assertFalse(displayWrite({ failures++ }) { failing.showMain(HandAngles(6, 6)) })
        assertFalse(displayWrite({ failures++ }) { failing.returnToTime() })
        assertEquals(2, failures)

        // A write the lock prevented is no failure, and a stopped caller is not turned into one.
        assertFalse(displayWrite({ failures++ }) { DialWriter(Watch()) { 0 }.showMain(HandAngles(6, 6)) })
        assertTrue(displayWrite({ failures++ }) { DialWriter(Watch()) { 1 }.showMain(HandAngles(6, 6)) })
        assertFailsWith<CancellationException> {
            displayWrite({ failures++ }) { throw CancellationException("Display stopped") }
        }
        assertEquals(2, failures)
    }

    @Test
    fun remoteSlotsGetTheirValidityOncePerConnectionBeforeTheFirstValues() = runTest {
        val watch = Watch(config = true)
        val writer = DialWriter(watch) { 3 }
        assertTrue(writer.show(listOf(5, 10, 28), threeHands.take(2), null))
        assertTrue(writer.show(listOf(5, 10, 28), threeHands.take(2), null))
        assertEquals<List<Any?>>(
            listOf(
                mapOf(203L to listOf(120L, 0L, 0L, 120L, 0L, 0L)),
                mapOf(201L to listOf(0L, 0L, 50L, 60L)),
                mapOf(200L to listOf(5L, 10L, 28L)),
                mapOf(201L to listOf(0L, 0L, 50L, 60L)),
                mapOf(200L to listOf(5L, 10L, 28L)),
            ),
            watch.packets,
        )
    }

    @Test
    fun lockTruncatesModesAndHandPairsToTheWritablePrefix() = runTest {
        val two = Watch()
        assertTrue(DialWriter(two) { 2 }.show(listOf(5, 10, 36), threeHands, null))
        assertEquals<List<Any?>>(
            listOf(mapOf(201L to listOf(0L, 0L, 50L, 60L)), mapOf(200L to listOf(5L, 10L))),
            two.packets,
        )

        val main = Watch()
        assertTrue(DialWriter(main) { 1 }.show(listOf(3, 10, 36), threeHands, null))
        assertEquals<List<Any?>>(listOf(mapOf(201L to listOf(0L, 0L)), mapOf(200L to listOf(3L))), main.packets)
    }

    @Test
    fun worldTimeOffsetIsOnlySentForAWritableWorldTimeFace() = runTest {
        val watch = Watch()
        DialWriter(watch) { 1 }.show(listOf(5, 1), null, 19 to 0)
        assertEquals<List<Any?>>(listOf(mapOf(200L to listOf(5L))), watch.packets)
    }

    @Test
    fun noWritableFacesWritesNothingAndReportsNotWritten() = runTest {
        val watch = Watch()
        val writer = DialWriter(watch) { 0 }
        assertFalse(writer.show(listOf(5, 10, 36), threeHands, 19 to 0))
        assertFalse(writer.showMain(HandAngles(6, 6)))
        assertFalse(writer.returnToTime())
        assertTrue(watch.packets.isEmpty())
    }

    @Test
    fun lockIsReadAtWriteTimeAndClampedToTheProtocolLimit() = runTest {
        val watch = Watch()
        var faces = 7
        val writer = DialWriter(watch) { faces }
        assertEquals(3, writer.writable)
        assertTrue(writer.showMain(HandAngles(6, 6)))
        faces = 0
        assertFalse(writer.showMain(HandAngles(12, 12)))
        faces = -1
        assertEquals(0, writer.writable)
        assertEquals(2, watch.packets.size)
    }

    @Test
    fun mainDisplayAndReturnToTimeOnlyTouchTheMainDial() = runTest {
        val watch = Watch()
        val writer = DialWriter(watch) { 1 }
        assertTrue(writer.showMain(HandAngles(6, 6)))
        assertTrue(writer.showMain(HandAngles(12, 12)))
        assertTrue(writer.returnToTime())
        assertTrue(writer.showMain(HandAngles(6, 6)))
        assertEquals<List<Any?>>(
            listOf(
                mapOf(201L to listOf(6L, 6L)),
                mapOf(200L to listOf(3L)),
                mapOf(201L to listOf(12L, 12L)),
                mapOf(200L to listOf(5L)),
                mapOf(201L to listOf(6L, 6L)),
                mapOf(200L to listOf(3L)),
            ),
            watch.packets,
        )
    }

    @Test
    fun accessChoicesBecomePrefixLengthsForTheFaceCount() {
        assertEquals(listOf(3, 1, 0), DialAccess.entries.map { it.writableFaces(3) })
        assertEquals(listOf(2, 1, 0), DialAccess.entries.map { it.writableFaces(2) })
        assertEquals(listOf(1, 1, 0), DialAccess.entries.map { it.writableFaces(1) })
        assertEquals(listOf(0, 0, 0), DialAccess.entries.map { it.writableFaces(0) })
        assertEquals(3, DialAccess.ALL.writableFaces(5))
        assertEquals(DialAccess.entries, DialAccess.options(2))
        assertEquals(listOf(DialAccess.ALL, DialAccess.NONE), DialAccess.options(1))
    }

    private class Watch(private val fail: Boolean = false, private val config: Boolean = false) :
        WatchCommandClient {
        val commands = mutableListOf<WatchCommand>()
        val packets = mutableListOf<Any?>()
        override fun hasCommand(command: WatchCommand) = config || command != WatchCommand.REMOTE_DATA_CONFIG
        override suspend fun send(command: WatchCommand, encode: (Int) -> ByteArray) {
            commands += command
            packets += MessagePack.decode(
                encode(
                    when (command) {
                        WatchCommand.DEFAULT_COMPLICATIONS -> 200
                        WatchCommand.REMOTE_DATA -> 201
                        WatchCommand.TIMEZONE -> 202
                        else -> 203
                    },
                ),
            )
            check(!fail) { "Injected failure" }
        }
    }
}
