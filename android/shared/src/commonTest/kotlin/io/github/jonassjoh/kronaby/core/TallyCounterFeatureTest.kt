package io.github.jonassjoh.kronaby.core

import io.github.jonassjoh.kronaby.core.actions.ActionAssignment
import io.github.jonassjoh.kronaby.core.actions.ActionTrigger
import io.github.jonassjoh.kronaby.core.actions.TallyCounter
import io.github.jonassjoh.kronaby.core.actions.TallyCounterFeature
import io.github.jonassjoh.kronaby.core.actions.TallyCounterSettings
import io.github.jonassjoh.kronaby.core.actions.WatchAction
import io.github.jonassjoh.kronaby.core.connection.WatchCommandClient
import io.github.jonassjoh.kronaby.core.protocol.MessagePack
import io.github.jonassjoh.kronaby.core.protocol.WatchButton
import io.github.jonassjoh.kronaby.core.protocol.WatchButtonEvent
import io.github.jonassjoh.kronaby.core.protocol.WatchCommand
import io.github.jonassjoh.kronaby.core.protocol.WatchGesture
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TallyCounterFeatureTest {
    @Test
    fun onlyAnUltraLongPressIsLeftToEmergencyWhileTheCounterRuns() {
        val left = WatchButton.entries.flatMap { button ->
            WatchGesture.entries.map { WatchButtonEvent(button.wireId, it.wireId) }
        }.filterNot(TallyCounterFeature(Commands())::claims).map { it.gesture }.toSet()
        assertEquals(setOf<WatchGesture?>(WatchGesture.ULTRA_LONG_PRESS), left)
    }

    @Test
    fun feedbackIncludesClampedAndResetInputsButIgnoresReleaseAndUnknownEvents() = runTest {
        val commands = Commands(feedback = true)
        val feature = TallyCounterFeature(commands)
        val enabled = TallyCounterSettings(vibrateOnInput = true)
        val top = WatchButtonEvent(0, WatchGesture.PRESS.wireId)
        val maximum = TallyCounter(3599, true)
        assertTrue(feature.wantsFeedback(maximum, top, null, enabled))
        assertTrue(feature.wantsFeedback(TallyCounter(0, true), WatchButtonEvent(1, 3), null, enabled))
        assertFalse(feature.wantsFeedback(maximum, top, null, TallyCounterSettings()))
        assertFalse(feature.wantsFeedback(maximum, WatchButtonEvent(0, 12), null, enabled))
        assertFalse(feature.wantsFeedback(maximum, WatchButtonEvent(0, 99), null, enabled))
        assertFalse(feature.wantsFeedback(maximum, WatchButtonEvent(99, 1), null, enabled))
        assertFalse(feature.wantsFeedback(maximum, WatchButtonEvent(0, 11), null, enabled))
        assertFalse(TallyCounterFeature(Commands()).wantsFeedback(maximum, top, null, enabled))
        val assignment = ActionAssignment(ActionTrigger(WatchButton.TOP, WatchGesture.PRESS), WatchAction.TALLY_COUNTER)
        assertTrue(feature.wantsFeedback(TallyCounter(), top, assignment, enabled))
        assertFalse(feature.wantsFeedback(TallyCounter(), top, null, enabled))
        feature.vibrateFeedback()
        assertEquals(mapOf(202L to listOf(150L)), commands.writes.single())
    }

    @Test
    fun assignedStartGestureIsConsumedBeforeModeControls() {
        val feature = TallyCounterFeature(Commands())
        val trigger = ActionTrigger(WatchButton.CROWN, WatchGesture.DOUBLE_PRESS)
        val assignment = ActionAssignment(trigger, WatchAction.TALLY_COUNTER)
        val event = WatchButtonEvent(WatchButton.CROWN.wireId, WatchGesture.DOUBLE_PRESS.wireId)
        val initial = TallyCounter(61)

        assertEquals(initial, feature.onEvent(initial, event, null))
        val active = feature.onEvent(initial, event, assignment)
        assertEquals(TallyCounter(61, true), active)
        assertEquals(TallyCounter(0, true), feature.onEvent(active, event, assignment))
        assertEquals(TallyCounter(0, true), feature.reset(active))
        assertEquals(initial, feature.exit(active))
    }

    private class Commands(feedback: Boolean = false) : WatchCommandClient {
        val writes = mutableListOf<Any?>()
        private val ids = buildMap {
            put(WatchCommand.DEFAULT_COMPLICATIONS, 200)
            put(WatchCommand.REMOTE_DATA, 201)
            if (feedback) put(WatchCommand.VIBRATOR_START, 202)
        }

        override fun hasCommand(command: WatchCommand): Boolean = command in ids

        override suspend fun send(command: WatchCommand, encode: (Int) -> ByteArray) {
            writes += MessagePack.decode(encode(ids.getValue(command)))
        }
    }
}
