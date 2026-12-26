package io.github.jonassjoh.kronaby.android.modules.location

import io.github.jonassjoh.kronaby.android.modules.FeatureMemory
import io.github.jonassjoh.kronaby.android.persistence.TestPreferences
import io.github.jonassjoh.kronaby.android.persistence.WatchActionStore
import io.github.jonassjoh.kronaby.core.actions.SavedPlace
import io.github.jonassjoh.kronaby.core.actions.WatchAction
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class BookmarkCaptureTest {
    private val place = SavedPlace(59.33, 18.06, 500.0, 1000)

    @Test
    fun captureIsExplicitBusyBoundedAndOnlyClaimsSuccessfullyStoredResults() = runTest {
        val store = FeatureMemory()
        val gate = CompletableDeferred<SavedPlace>()
        var foreground = false
        var failures = 0
        val capture = BookmarkCapture(this, { foreground }, { gate.await() }, { failures++ })
        capture.load(store)
        assertFalse(capture.capture())
        foreground = true
        assertTrue(capture.capture())
        assertFalse(capture.capture())
        runCurrent()
        assertTrue(capture.working)
        assertNull(capture.place.value)
        gate.complete(place)
        advanceUntilIdle()
        assertEquals(place, capture.place.value)
        assertEquals(place, SavedPlace.decode(store.string(BookmarkCapture.KEY)))
        assertFalse(capture.working)
        assertEquals(1, store.writes)
        assertEquals(0, failures)
    }

    @Test
    fun backgroundAndFailurePreserveOldBookmarkWithoutRetryAndOnlyBackgroundIsSilent() = runTest {
        for (failure in listOf("background", "fetch", "storage")) {
            val store = FeatureMemory()
            store.values[BookmarkCapture.KEY] = place.encode()
            val gate = CompletableDeferred<Unit>()
            var foreground = true
            var failures = 0
            var requests = 0
            val capture = BookmarkCapture(
                this,
                { foreground },
                {
                    requests++
                    gate.await()
                    if (failure == "fetch") error("No location")
                    place.copy(latitude = 1.0)
                },
                { failures++ },
            )
            capture.load(store)
            capture.capture()
            runCurrent()
            if (failure == "background") foreground = false
            store.fail = failure == "storage"
            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(place, capture.place.value)
            assertEquals(place, SavedPlace.decode(store.string(BookmarkCapture.KEY)))
            assertEquals(1, requests)
            assertEquals(if (failure in listOf("fetch", "storage")) 1 else 0, failures)
        }
    }

    @Test
    fun staleCompletionAndCleanupCannotAffectTheNewWatchOrItsPendingCapture() = runTest {
        val first = FeatureMemory()
        val second = FeatureMemory()
        val gates = listOf(CompletableDeferred<Unit>(), CompletableDeferred<Unit>())
        var request = 0
        val capture = BookmarkCapture(
            this,
            { true },
            {
                val index = request++
                withContext(NonCancellable) { gates[index].await() }
                place.copy(latitude = index.toDouble())
            },
            { error("No platform failure expected") },
        )
        capture.load(first)
        capture.capture()
        runCurrent()
        capture.load(second)
        capture.capture()
        runCurrent()
        gates[0].complete(Unit)
        runCurrent()
        assertTrue(capture.working)
        assertNull(capture.place.value)
        assertTrue(first.values.isEmpty())
        gates[1].complete(Unit)
        advanceUntilIdle()
        assertEquals(1.0, capture.place.value?.latitude)
        assertFalse(capture.working)
    }

    @Test
    fun explicitClearCancelsPendingCaptureAndFailureDoesNotClaimRemoval() = runTest {
        val store = FeatureMemory()
        store.values[BookmarkCapture.KEY] = place.encode()
        val gate = CompletableDeferred<Unit>()
        var failures = 0
        val capture = BookmarkCapture(this, { true }, {
            gate.await()
            place
        }, { failures++ })
        capture.load(store)
        store.fail = true
        assertFalse(capture.clear())
        assertEquals(place, capture.place.value)
        store.fail = false
        capture.capture()
        runCurrent()
        assertTrue(capture.clear())
        gate.complete(Unit)
        advanceUntilIdle()
        assertNull(capture.place.value)
        assertNull(SavedPlace.decode(store.string(BookmarkCapture.KEY)))
        assertEquals(1, failures)
    }

    @Test
    fun savedPlacesRemainScopedToOriginalAndCopyPreferences() {
        val root = WatchActionStore(TestPreferences().instance)
        val original = root.forModule(WatchAction.LOCATION_BOOKMARK)
        val copy = root.forModule(WatchAction.LOCATION_BOOKMARK.instance(2))
        original.edit(durable = true) { it.string(BookmarkCapture.KEY, place.encode()) }
        assertEquals(place, SavedPlace.decode(original.string(BookmarkCapture.KEY)))
        assertNull(SavedPlace.decode(copy.string(BookmarkCapture.KEY)))
    }
}
