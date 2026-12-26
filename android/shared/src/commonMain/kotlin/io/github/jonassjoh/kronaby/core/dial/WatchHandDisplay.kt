package io.github.jonassjoh.kronaby.core.dial

import io.github.jonassjoh.kronaby.core.actions.WatchAction
import kotlinx.coroutines.CancellationException

/** Module-facing display boundary; the host owns serialization, saved-face restoration and ownership. */
interface WatchHandDisplay {
    /** False when the user's dial lock keeps this app off the main dial; main-hand modes are then unavailable. */
    val mainDialWritable: Boolean

    /** Like [restore], false also after a failed write; the host has then ended the connection. Neither throws. */
    suspend fun showMainHands(hands: HandAngles, owner: WatchAction): Boolean
    suspend fun restore(owner: WatchAction, cleanup: Boolean = false): Boolean
}

/**
 * A display write for callers that run in plain coroutines: its failure is not thrown at them. [failed] ends the
 * connection and the result is false. Cancellation passes through.
 */
suspend fun displayWrite(failed: () -> Unit, write: suspend () -> Boolean): Boolean = try {
    write()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    failed()
    false
}
