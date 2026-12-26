package io.github.jonassjoh.kronaby.android.alarm

import kotlinx.coroutines.CompletableDeferred
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class WakeTimesTest {
    @Test
    fun theAlarmIsForTheEarliestEndAndOnlyEndedWaitsAreTakenOut() {
        val times = WakeTimes()
        val shortWait = CompletableDeferred<Unit>()
        val longWait = CompletableDeferred<Unit>()
        assertNull(times.next)

        times.add(longWait, 600_000)
        times.add(shortWait, 60_000)
        assertEquals(60_000L, times.next)
        assertEquals(emptyList(), times.takeEnded(59_999))

        assertEquals(listOf(shortWait), times.takeEnded(60_000))
        assertEquals(600_000L, times.next)
        // The phone slept past the end: still taken out, however late.
        assertEquals(listOf(longWait), times.takeEnded(900_000))
        assertNull(times.next)
    }

    @Test
    fun aCancelledWaitNoLongerCounts() {
        val times = WakeTimes()
        val cancelled = CompletableDeferred<Unit>()
        val running = CompletableDeferred<Unit>()
        times.add(cancelled, 60_000)
        times.add(running, 120_000)

        times.remove(cancelled)
        assertEquals(120_000L, times.next)
        assertEquals(listOf(running), times.takeEnded(120_000))
        times.remove(running)
        assertNull(times.next)
    }
}
