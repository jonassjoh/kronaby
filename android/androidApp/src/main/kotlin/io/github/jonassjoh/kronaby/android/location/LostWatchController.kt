package io.github.jonassjoh.kronaby.android.location

import io.github.jonassjoh.kronaby.android.R
import io.github.jonassjoh.kronaby.android.persistence.ModulePreferences
import io.github.jonassjoh.kronaby.core.actions.SavedPlace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class LostWatchState(
    val selected: Boolean = false,
    val enabled: Boolean = false,
    val place: SavedPlace? = null,
    val busy: Boolean = false,
    val message: Int? = null,
)

/** Optional phone-location estimate after unexpected loss. No background permission, retry or upload. */
class LostWatchController(
    private val scope: CoroutineScope,
    private val foreground: () -> Boolean,
    private val permitted: () -> Boolean,
    /** The app itself is ending the connection (app left, disconnect in the app): that is no loss. */
    private val closedByApp: () -> Boolean = { false },
    private val fetch: suspend () -> SavedPlace,
) {
    private val mutableState = MutableStateFlow(LostWatchState())
    val state = mutableState.asStateFlow()
    private var preferences: ModulePreferences? = null
    private var watchKey: String? = null
    private var armed = false
    private var generation = 0
    private var job: Job? = null

    fun load(store: ModulePreferences?, deviceKey: String? = null) {
        // Every connection attempt loads its watch again. For the same watch that is no intentional disconnect:
        // the wait after a loss goes on until the watch is ready again.
        if (store != null && deviceKey != null && deviceKey == watchKey) {
            armed = false
            return
        }
        intentionalDisconnect()
        watchKey = deviceKey.takeIf { store != null }
        preferences = store
        mutableState.value = LostWatchState(
            selected = store != null,
            enabled = store?.boolean(ENABLED) == true,
            place = SavedPlace.decode(store?.string(PLACE).orEmpty()),
        )
    }

    fun ready() {
        cancelPending()
        armed = true
    }

    fun intentionalDisconnect() {
        armed = false
        cancelPending()
    }

    fun cancelPending() {
        generation++
        job?.cancel()
        mutableState.value = state.value.copy(busy = false)
    }

    fun disconnected() {
        if (!armed) return
        armed = false
        val store = preferences ?: return
        if (!state.value.enabled || closedByApp() || !foreground() || !permitted()) return
        val token = ++generation
        mutableState.value = state.value.copy(busy = true, message = null)
        job = scope.launch {
            try {
                delay(LOSS_DELAY_MILLIS)
                if (!current(token, store)) return@launch
                val place = fetch()
                if (!current(token, store)) return@launch
                store.edit(durable = true) { it.string(PLACE, place.encode()) }
                mutableState.value = state.value.copy(place = place)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (token == generation && preferences === store) {
                    mutableState.value = state.value.copy(message = R.string.lost_watch_failed)
                }
            } finally {
                if (token == generation && preferences === store) mutableState.value = state.value.copy(busy = false)
            }
        }
    }

    private fun current(token: Int, store: ModulePreferences): Boolean =
        token == generation && preferences === store && state.value.enabled && foreground() && permitted()

    fun setEnabled(enabled: Boolean): Boolean {
        val store = preferences ?: return false
        if (enabled && !permitted()) {
            mutableState.value = state.value.copy(message = R.string.lost_watch_permission)
            return false
        }
        return try {
            store.edit(durable = true) { it.boolean(ENABLED, enabled) }
            if (!enabled) cancelPending()
            mutableState.value = state.value.copy(enabled = enabled)
            true
        } catch (_: Exception) {
            mutableState.value = state.value.copy(message = R.string.lost_watch_failed)
            false
        }
    }

    fun clear(): Boolean {
        val store = preferences ?: return false
        cancelPending()
        return try {
            store.edit(durable = true) { it.string(PLACE, "") }
            mutableState.value = state.value.copy(place = null)
            true
        } catch (_: Exception) {
            mutableState.value = state.value.copy(message = R.string.lost_watch_failed)
            false
        }
    }

    companion object {
        const val LOSS_DELAY_MILLIS = 10_000L
        private const val ENABLED = "lost-watch.enabled"
        private const val PLACE = "lost-watch.place.v1"
    }
}
