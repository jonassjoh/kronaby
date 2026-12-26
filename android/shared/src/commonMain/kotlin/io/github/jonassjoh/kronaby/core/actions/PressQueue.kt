package io.github.jonassjoh.kronaby.core.actions

import io.github.jonassjoh.kronaby.core.protocol.WatchButtonEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Presses made while an alert (a notification, a reminder, a phone alert, a call's pulses) has the watch. The first
 * one ends what the hands show; once the watch is [free], all are handled in the order they came, so that a release
 * never overtakes its hold. A watch that stays busy drops them: an action that late would come as a surprise.
 * Call from one thread only.
 */
class PressQueue(
    private val scope: CoroutineScope,
    private val elapsedMillis: () -> Long,
    private val alerting: () -> Boolean,
    private val free: () -> Boolean,
    private val endHands: () -> Unit,
    private val handle: (WatchButtonEvent) -> Unit,
    private val dropped: () -> Unit = {},
) {
    private val presses = ArrayDeque<WatchButtonEvent>()
    private var job: Job? = null

    /** A press waits for the watch: no further alert may take it first. */
    val waiting: Boolean get() = presses.isNotEmpty()

    /**
     * Handles [event] at once, or after the alert under way. [actions] are the enabled ones it starts. Without any
     * (a release, an unused gesture) it leaves the hands alone and only keeps its place behind earlier presses.
     * Returns the job of a wait that begins with this press.
     */
    fun offer(event: WatchButtonEvent, actions: List<WatchAction>): Job? {
        val atOnce = actions.any { it.base in AT_ONCE }
        val mustWait = waiting || (actions.isNotEmpty() && alerting())
        if (atOnce || !mustWait) {
            handle(event)
            // What such an action still wants from the watch (its confirming pulses) needs the hands to end, too.
            if (atOnce && alerting()) endHands()
            return null
        }
        presses.addLast(event)
        if (presses.size > 1) return null
        return handleOnceFree().also { job = it }
    }

    fun clear() {
        presses.clear()
        job?.cancel()
    }

    private fun handleOnceFree(): Job {
        val deadline = elapsedMillis() + MAX_WAIT_MILLIS
        return scope.launch {
            while (!free() && elapsedMillis() < deadline) {
                // Asked again each time: hands may still be on their way to the dial.
                endHands()
                delay(POLL_MILLIS)
            }
            // Also after a wait that a sleeping phone stretched.
            if (elapsedMillis() >= deadline) {
                presses.clear()
                dropped()
            }
            while (presses.isNotEmpty()) handle(presses.removeFirst())
        }
    }

    companion object {
        const val MAX_WAIT_MILLIS = 10_000L
        private const val POLL_MILLIS = 50L

        /** These only act on the phone and must not wait for the watch. */
        private val AT_ONCE = setOf(
            WatchAction.EMERGENCY,
            WatchAction.STOP_ALARM,
            WatchAction.SNOOZE_ALARM,
            WatchAction.QUIET_CALL,
            WatchAction.DECLINE_CALL,
            WatchAction.LOCATION_BOOKMARK,
        )
    }
}
