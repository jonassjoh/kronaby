package io.github.jonassjoh.kronaby.core.actions

import io.github.jonassjoh.kronaby.core.connection.WatchCommandClient
import io.github.jonassjoh.kronaby.core.protocol.WatchButtonEvent
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** The phone's Do Not Disturb state; reading it each time avoids a stale local flag. */
interface PhoneDoNotDisturb {
    var active: Boolean
}

/**
 * The state the phone reports once a change had time to take effect. A phone may apply it a moment after the call,
 * or not at all: since Android 15 an app only ends the Do Not Disturb it started itself.
 */
suspend fun PhoneDoNotDisturb.settled(wanted: Boolean): Boolean {
    withTimeoutOrNull(DND_SETTLE_WAIT_MILLIS) { while (active != wanted) delay(DND_SETTLE_POLL_MILLIS) }
    return active
}

const val DND_SETTLE_WAIT_MILLIS = 2_000L
private const val DND_SETTLE_POLL_MILLIS = 100L

/** Toggles the phone's Do Not Disturb. Feedback, if any, is left to the platform module. */
class PhoneDndFeature(watch: WatchCommandClient, action: WatchAction = WatchAction.PHONE_DND) :
    ButtonActionFeature(watch, action) {
    /** Returns the new state, or null when the event is not for this module. */
    fun onEvent(event: WatchButtonEvent, assignment: ActionAssignment?, dnd: PhoneDoNotDisturb): Boolean? {
        var result: Boolean? = null
        perform(event, assignment) {
            val target = !dnd.active
            dnd.active = target
            result = target
        }
        return result
    }
}

/** Hands a button press to other apps (Tasker, Automate, MacroDroid) as a broadcast. */
class IntentBroadcastFeature(watch: WatchCommandClient, action: WatchAction = WatchAction.INTENT_BROADCAST) :
    ButtonActionFeature(watch, action) {
    fun onEvent(event: WatchButtonEvent, assignment: ActionAssignment?, broadcast: () -> Unit) {
        perform(event, assignment, broadcast)
    }
}
