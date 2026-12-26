package io.github.jonassjoh.kronaby.core

import io.github.jonassjoh.kronaby.core.actions.ActionAssignment
import io.github.jonassjoh.kronaby.core.actions.ActionTrigger
import io.github.jonassjoh.kronaby.core.actions.DND_SETTLE_WAIT_MILLIS
import io.github.jonassjoh.kronaby.core.actions.PhoneDndFeature
import io.github.jonassjoh.kronaby.core.actions.PhoneDoNotDisturb
import io.github.jonassjoh.kronaby.core.actions.WatchAction
import io.github.jonassjoh.kronaby.core.actions.settled
import io.github.jonassjoh.kronaby.core.connection.WatchCommandClient
import io.github.jonassjoh.kronaby.core.protocol.WatchButton
import io.github.jonassjoh.kronaby.core.protocol.WatchButtonEvent
import io.github.jonassjoh.kronaby.core.protocol.WatchCommand
import io.github.jonassjoh.kronaby.core.protocol.WatchGesture
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class PhoneDndFeatureTest {
    private val event = WatchButtonEvent(0, 1)
    private val assignment =
        ActionAssignment(ActionTrigger(WatchButton.TOP, WatchGesture.PRESS), WatchAction.PHONE_DND)
    private object Commands : WatchCommandClient {
        override fun hasCommand(command: WatchCommand) = command == WatchCommand.BUTTON
        override suspend fun send(command: WatchCommand, encode: (Int) -> ByteArray) = error("No watch writes")
    }

    /** A phone that takes a change at once, later ([applyLater]) or, like Android 15 for foreign rules, never. */
    private class Phone(var reported: Boolean, val refuses: Boolean = false) : PhoneDoNotDisturb {
        var applyLater: ((Boolean) -> Unit)? = null
        override var active: Boolean
            get() = reported
            set(value) {
                if (refuses) return
                applyLater?.invoke(value) ?: run { reported = value }
            }
    }

    @Test
    fun aPressAsksForTheOppositeOfWhatThePhoneReports() {
        val phone = Phone(reported = false)
        val feature = PhoneDndFeature(Commands)
        assertEquals(true, feature.onEvent(event, assignment, phone))
        assertTrue(phone.active)
        assertEquals(false, feature.onEvent(event, assignment, phone))
        assertFalse(phone.active)
        assertEquals(null, feature.onEvent(WatchButtonEvent(0, 12), assignment, phone))
    }

    @Test
    fun aRefusedChangeSettlesOnWhatThePhoneStillReports() = runTest {
        val phone = Phone(reported = true, refuses = true)
        val wanted = checkNotNull(PhoneDndFeature(Commands).onEvent(event, assignment, phone))
        assertFalse(wanted)
        assertTrue(phone.settled(wanted))
        assertEquals(DND_SETTLE_WAIT_MILLIS, testScheduler.currentTime)
    }

    @Test
    fun aChangeAppliedAMomentLaterCountsAndAnImmediateOneDoesNotWait() = runTest {
        val phone = Phone(reported = false)
        phone.applyLater = { value ->
            launch {
                delay(250)
                phone.reported = value
            }
        }
        val wanted = checkNotNull(PhoneDndFeature(Commands).onEvent(event, assignment, phone))
        assertTrue(phone.settled(wanted))
        assertTrue(testScheduler.currentTime < DND_SETTLE_WAIT_MILLIS)
        val immediate = Phone(reported = true)
        val started = testScheduler.currentTime
        assertFalse(immediate.settled(checkNotNull(PhoneDndFeature(Commands).onEvent(event, assignment, immediate))))
        assertEquals(started, testScheduler.currentTime)
    }
}
