package io.github.jonassjoh.kronaby.android.location

import io.github.jonassjoh.kronaby.android.modules.FeatureMemory
import io.github.jonassjoh.kronaby.core.actions.SavedPlace
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class LostWatchControllerTest {
    private val place = SavedPlace(59.3, 18.0, 12.0, 1_000)

    @Test
    fun optInAndReadyConnectionAreRequiredAndDuplicateLossIsIgnored() = runTest {
        val store = FeatureMemory()
        var calls = 0
        val controller = LostWatchController(this, { true }, { true }) {
            calls++
            place
        }
        controller.load(store)
        controller.ready()
        controller.disconnected()
        advanceTimeBy(20_000)
        runCurrent()
        assertEquals(0, calls)
        assertTrue(controller.setEnabled(true))
        controller.disconnected()
        assertFalse(controller.state.value.busy)
        controller.ready()
        controller.disconnected()
        controller.disconnected()
        advanceTimeBy(9_999)
        runCurrent()
        assertEquals(0, calls)
        advanceTimeBy(1)
        runCurrent()
        assertEquals(1, calls)
        assertEquals(place, controller.state.value.place)
        val reopened = LostWatchController(this, { true }, { true }) { error("No automatic fetch on load") }
        reopened.load(store)
        assertEquals(place, reopened.state.value.place)
        assertTrue(reopened.state.value.enabled)
    }

    @Test
    fun reconnectionIntentionalDisconnectHidingAndDisableCancelPendingCapture() = runTest {
        for (cancel in listOf<(LostWatchController) -> Unit>(
            { it.ready() },
            { it.intentionalDisconnect() },
            { it.cancelPending() },
            { it.setEnabled(false) },
        )) {
            var calls = 0
            val controller = LostWatchController(this, { true }, { true }) {
                calls++
                place
            }
            controller.load(FeatureMemory())
            controller.setEnabled(true)
            controller.ready()
            controller.disconnected()
            assertTrue(controller.state.value.busy)
            cancel(controller)
            advanceTimeBy(20_000)
            runCurrent()
            assertEquals(0, calls)
            assertFalse(controller.state.value.busy)
        }
    }

    @Test
    fun aConnectionAttemptToTheSameWatchKeepsThePendingCaptureAndAnotherWatchCancelsIt() = runTest {
        val store = FeatureMemory()
        var calls = 0
        val controller = LostWatchController(this, { true }, { true }) {
            calls++
            place
        }
        controller.load(store, "first watch")
        controller.setEnabled(true)
        controller.ready()
        controller.disconnected()
        advanceTimeBy(5_000)
        // The reconnection attempt loads the watch again and fails: neither ends the wait or starts a second one.
        controller.load(FeatureMemory(), "first watch")
        controller.disconnected()
        assertTrue(controller.state.value.busy)
        assertTrue(controller.state.value.enabled)
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(1, calls)
        assertEquals(place, controller.state.value.place)
        assertEquals(place, SavedPlace.decode(store.string("lost-watch.place.v1")))
        controller.ready()
        controller.disconnected()
        controller.load(FeatureMemory(), "second watch")
        advanceTimeBy(20_000)
        runCurrent()
        assertEquals(1, calls)
        assertFalse(controller.state.value.busy)
    }

    @Test
    fun aConnectionTheAppClosesItselfIsNoLossEvenWithLocationAllowedAllTheTime() = runTest {
        var closing = true
        var calls = 0
        val controller = LostWatchController(this, { true }, { true }, { closing }) {
            calls++
            place
        }
        controller.load(FeatureMemory())
        controller.setEnabled(true)
        controller.ready()
        // The app is left without a background connection: the runtime disconnects, location stays allowed.
        controller.disconnected()
        closing = false
        controller.disconnected()
        assertFalse(controller.state.value.busy)
        advanceTimeBy(20_000)
        runCurrent()
        assertEquals(0, calls)
        // A loss that came first keeps its wait when the app tidies up the dead connection afterwards.
        controller.ready()
        controller.disconnected()
        closing = true
        controller.disconnected()
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(1, calls)
        assertEquals(place, controller.state.value.place)
    }

    @Test
    fun permissionAndForegroundAreCheckedBeforeAndAfterFetching() = runTest {
        var foreground = true
        var allowed = false
        var calls = 0
        val pending = CompletableDeferred<SavedPlace>()
        val controller = LostWatchController(this, { foreground }, { allowed }) {
            calls++
            pending.await()
        }
        controller.load(FeatureMemory())
        assertFalse(controller.setEnabled(true))
        allowed = true
        controller.setEnabled(true)
        controller.ready()
        foreground = false
        controller.disconnected()
        foreground = true
        advanceTimeBy(20_000)
        runCurrent()
        assertEquals(0, calls)
        controller.ready()
        controller.disconnected()
        allowed = false
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(0, calls)
        allowed = true
        controller.ready()
        controller.disconnected()
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(1, calls)
        foreground = false
        pending.complete(place)
        runCurrent()
        assertNull(controller.state.value.place)
        assertFalse(controller.state.value.busy)
    }

    @Test
    fun staleResultsCannotWriteToEitherWatchOrUnlockAnotherCapture() = runTest {
        val first = FeatureMemory()
        val second = FeatureMemory()
        val old = CompletableDeferred<SavedPlace>()
        val next = CompletableDeferred<SavedPlace>()
        var calls = 0
        val controller = LostWatchController(this, { true }, { true }) {
            calls++
            if (calls == 1) withContext(NonCancellable) { old.await() } else next.await()
        }
        controller.load(first)
        controller.setEnabled(true)
        controller.ready()
        controller.disconnected()
        advanceTimeBy(10_000)
        runCurrent()
        controller.load(second)
        controller.setEnabled(true)
        controller.ready()
        controller.disconnected()
        advanceTimeBy(10_000)
        runCurrent()
        old.complete(place)
        runCurrent()
        assertTrue(controller.state.value.busy)
        assertNull(controller.state.value.place)
        next.complete(place.copy(latitude = 60.0))
        runCurrent()
        assertEquals(60.0, controller.state.value.place?.latitude)
        controller.load(first)
        assertNull(controller.state.value.place)
    }

    @Test
    fun failureAndFailedClearPreserveThePreviousDatedPlace() = runTest {
        val store = FeatureMemory()
        var failFetch = false
        val controller = LostWatchController(this, { true }, { true }) {
            if (failFetch) error("No fix") else place
        }
        controller.load(store)
        controller.setEnabled(true)
        controller.ready()
        controller.disconnected()
        advanceTimeBy(10_000)
        runCurrent()
        failFetch = true
        controller.ready()
        controller.disconnected()
        advanceTimeBy(10_000)
        runCurrent()
        assertEquals(place, controller.state.value.place)
        store.fail = true
        assertFalse(controller.clear())
        assertFalse(controller.setEnabled(false))
        assertTrue(controller.state.value.enabled)
        assertEquals(place, controller.state.value.place)
        store.fail = false
        assertTrue(controller.clear())
        assertNull(controller.state.value.place)
    }
}
