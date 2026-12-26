package io.github.jonassjoh.kronaby.android.alarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.os.SystemClock
import io.github.jonassjoh.kronaby.android.alerts.ChimeAlarm
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/** When the running waits of all watch slots end, in elapsed-realtime milliseconds. Confined to the main thread. */
internal class WakeTimes {
    private val times = mutableMapOf<CompletableDeferred<Unit>, Long>()

    val next: Long? get() = times.values.minOrNull()

    fun add(reached: CompletableDeferred<Unit>, endsAt: Long) {
        times[reached] = endsAt
    }

    fun remove(reached: CompletableDeferred<Unit>) {
        times.remove(reached)
    }

    /** Takes out the waits whose end has come at [now]. */
    fun takeEnded(now: Long): List<CompletableDeferred<Unit>> {
        val ended = times.filterValues { it <= now }.keys.toList()
        ended.forEach(times::remove)
        return ended
    }
}

/**
 * Wakes the phone for the end of a wait in the app: a timer, or a pause of the phone-out-of-range alert. The wait
 * itself stands still while the phone sleeps. With the "Alarms & reminders" consent the alarm is exact; without it
 * Android may deliver it some minutes late.
 */
internal object WakeAlarm {
    private const val REQUEST = 4204
    private const val AWAKE_MILLIS = 45_000L
    private val times = WakeTimes()

    /** Returns when [endsAt] (elapsed realtime) has come: woken by the alarm, or after waiting for [duration]. */
    suspend fun awaitEnd(context: Context, endsAt: Long, duration: Long) {
        val reached = CompletableDeferred<Unit>()
        times.add(reached, endsAt)
        schedule(context)
        try {
            withTimeoutOrNull(duration) { reached.await() }
        } finally {
            times.remove(reached)
            schedule(context)
        }
    }

    /** The alarm went off: the waits whose end has come go on, and the alarm is armed for the next end. */
    fun fired(context: Context) {
        val ended = times.takeEnded(SystemClock.elapsedRealtime())
        schedule(context)
        if (ended.isEmpty()) return
        // What follows (pulses, hands and their way back, a settings write) has to happen before the phone sleeps.
        runCatching {
            context.getSystemService(PowerManager::class.java)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "KronabyUnofficial:WakeAlarm")
                ?.acquire(AWAKE_MILLIS)
        }
        ended.forEach { it.complete(Unit) }
    }

    /** Arms the alarm for the earliest end, or clears it when nothing waits. Safe to repeat. */
    private fun schedule(context: Context) {
        val manager = context.getSystemService(AlarmManager::class.java) ?: return
        val next = times.next
        if (next == null) {
            manager.cancel(intent(context))
            return
        }
        try {
            if (ChimeAlarm.exactAllowed(context)) {
                manager.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, next, intent(context))
                return
            }
        } catch (_: SecurityException) {
            // The consent was withdrawn between the check and the call.
        }
        manager.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, next, intent(context))
    }

    private fun intent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context,
        REQUEST,
        Intent(context, WakeReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )
}

/** Runs when the earliest wait has ended. */
class WakeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = WakeAlarm.fired(context.applicationContext)
}
