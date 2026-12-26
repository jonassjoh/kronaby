package io.github.jonassjoh.kronaby.android.modules.location

import io.github.jonassjoh.kronaby.android.persistence.ModulePreferences
import io.github.jonassjoh.kronaby.core.actions.SavedPlace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** One-shot, module-scoped capture. Old/cancelled results cannot replace another watch's saved place. */
internal class BookmarkCapture(
    private val scope: CoroutineScope,
    /** App on screen, or location allowed in the background. */
    private val allowed: () -> Boolean,
    private val fetch: suspend () -> SavedPlace,
    private val failed: () -> Unit,
) {
    private val mutablePlace = MutableStateFlow<SavedPlace?>(null)
    private val mutableBusy = MutableStateFlow(false)
    val place = mutablePlace.asStateFlow()
    val busy = mutableBusy.asStateFlow()
    private var store: ModulePreferences? = null
    private var job: Job? = null
    private var generation = 0
    val working get() = mutableBusy.value

    fun load(preferences: ModulePreferences?) {
        cancel()
        store = preferences
        mutablePlace.value = SavedPlace.decode(preferences?.string(KEY).orEmpty())
    }

    fun cancel() {
        generation++
        job?.cancel()
        mutableBusy.value = false
    }

    fun clear(): Boolean {
        val preferences = store ?: return false
        cancel()
        return try {
            preferences.edit(durable = true) { it.string(KEY, "") }
            mutablePlace.value = null
            true
        } catch (_: Exception) {
            failed()
            false
        }
    }

    fun capture(): Boolean {
        val preferences = store ?: return false
        if (working || !allowed()) return false
        val token = generation
        mutableBusy.value = true
        job = scope.launch {
            try {
                val value = fetch()
                if (token != generation || store !== preferences || !allowed()) return@launch
                preferences.edit(durable = true) { it.string(KEY, value.encode()) }
                mutablePlace.value = value
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (token == generation && store === preferences) failed()
            } finally {
                if (token == generation && store === preferences) mutableBusy.value = false
            }
        }
        return true
    }

    companion object {
        const val KEY = "location.bookmark.v1"
    }
}
