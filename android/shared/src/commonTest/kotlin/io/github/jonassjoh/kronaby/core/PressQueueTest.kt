package io.github.jonassjoh.kronaby.core

import io.github.jonassjoh.kronaby.core.actions.PressQueue
import io.github.jonassjoh.kronaby.core.actions.WatchAction
import io.github.jonassjoh.kronaby.core.protocol.WatchButton
import io.github.jonassjoh.kronaby.core.protocol.WatchButtonEvent
import io.github.jonassjoh.kronaby.core.protocol.WatchGesture
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class PressQueueTest {
    private val press = event(WatchGesture.PRESS)
    private val hold = event(WatchGesture.LONG_PRESS)
    private val release = event(WatchGesture.LONG_PRESS_RELEASE)
    private val music = listOf(WatchAction.MEDIA_PLAY_PAUSE)
    private val volume = listOf(WatchAction.VOLUME_UP)

    private fun event(gesture: WatchGesture) = WatchButtonEvent(WatchButton.TOP.wireId, gesture.wireId)

    private class Fixture(scope: TestScope) {
        var alerting = false
        var free = true
        var asleepMillis = 0L
        var handsEnded = 0
        var dropped = 0
        val handled = mutableListOf<WatchButtonEvent>()
        val queue = PressQueue(
            scope,
            { scope.currentTime + asleepMillis },
            { alerting },
            { free },
            { handsEnded++ },
            { handled += it },
            { dropped++ },
        )

        fun alertStarts() {
            alerting = true
            free = false
        }

        fun alertEnds() {
            alerting = false
            free = true
        }
    }

    @Test
    fun withoutAnAlertAPressIsHandledAtOnceEvenOnABusyWatch() = runTest {
        val fixture = Fixture(this)
        assertNull(fixture.queue.offer(press, music))
        fixture.free = false
        assertNull(fixture.queue.offer(press, music))
        assertEquals(listOf(press, press), fixture.handled)
        assertEquals(0, fixture.handsEnded)
    }

    @Test
    fun aPressEndsTheHandsAndIsHandledOnceTheWatchIsFree() = runTest {
        val fixture = Fixture(this)
        fixture.alertStarts()
        assertNotNull(fixture.queue.offer(press, music))
        runCurrent()
        assertTrue(fixture.queue.waiting)
        assertTrue(fixture.handsEnded > 0)
        assertEquals(emptyList(), fixture.handled)
        // The alert is over, but another write still has the watch.
        fixture.alerting = false
        advanceTimeBy(500)
        assertEquals(emptyList(), fixture.handled)
        fixture.free = true
        advanceUntilIdle()
        assertEquals(listOf(press), fixture.handled)
        assertFalse(fixture.queue.waiting)
        assertEquals(0, fixture.dropped)
    }

    @Test
    fun aReleaseStaysBehindTheHoldThatWaits() = runTest {
        val fixture = Fixture(this)
        fixture.alertStarts()
        fixture.queue.offer(hold, volume)
        advanceTimeBy(100)
        // One wait for all: the release and a press after the alert has ended join it.
        assertNull(fixture.queue.offer(release, emptyList()))
        fixture.alertEnds()
        assertNull(fixture.queue.offer(press, music))
        advanceUntilIdle()
        assertEquals(listOf(hold, release, press), fixture.handled)
    }

    @Test
    fun aReleaseOrAnUnusedGestureLeavesTheHandsAlone() = runTest {
        val fixture = Fixture(this)
        fixture.alertStarts()
        assertNull(fixture.queue.offer(release, emptyList()))
        assertEquals(listOf(release), fixture.handled)
        assertEquals(0, fixture.handsEnded)
    }

    @Test
    fun urgentActionsDoNotWaitButEndTheHands() = runTest {
        val urgent = listOf(
            WatchAction.EMERGENCY,
            WatchAction.STOP_ALARM,
            WatchAction.SNOOZE_ALARM,
            WatchAction.QUIET_CALL,
            WatchAction.DECLINE_CALL,
            WatchAction.LOCATION_BOOKMARK,
        )
        for (action in urgent) {
            val fixture = Fixture(this)
            fixture.alertStarts()
            assertNull(fixture.queue.offer(press, listOf(action)))
            assertEquals(listOf(press), fixture.handled)
            assertEquals(1, fixture.handsEnded)
        }
        // Not even behind a press that waits.
        val fixture = Fixture(this)
        fixture.alertStarts()
        fixture.queue.offer(hold, volume)
        fixture.queue.offer(press, listOf(WatchAction.EMERGENCY))
        assertEquals(listOf(press), fixture.handled)
        fixture.queue.clear()
    }

    @Test
    fun aWatchThatStaysBusyDropsThePresses() = runTest {
        val fixture = Fixture(this)
        fixture.alertStarts()
        fixture.queue.offer(hold, volume)
        fixture.queue.offer(release, emptyList())
        advanceUntilIdle()
        assertEquals(PressQueue.MAX_WAIT_MILLIS, currentTime)
        assertEquals(1, fixture.dropped)
        assertFalse(fixture.queue.waiting)
        fixture.alertEnds()
        fixture.queue.offer(press, music)
        assertEquals(listOf(press), fixture.handled)
    }

    @Test
    fun aPressThatASleepingPhoneHeldUpIsNotRunLate() = runTest {
        val fixture = Fixture(this)
        fixture.alertStarts()
        fixture.queue.offer(press, music)
        runCurrent()
        fixture.asleepMillis = 60_000
        fixture.alertEnds()
        advanceUntilIdle()
        assertEquals(emptyList(), fixture.handled)
        assertEquals(1, fixture.dropped)
    }

    @Test
    fun aDisconnectForgetsWhatWaits() = runTest {
        val fixture = Fixture(this)
        fixture.alertStarts()
        fixture.queue.offer(press, music)
        runCurrent()
        fixture.queue.clear()
        fixture.alertEnds()
        advanceUntilIdle()
        assertEquals(emptyList(), fixture.handled)
        assertEquals(0, fixture.dropped)
        assertFalse(fixture.queue.waiting)
    }
}
