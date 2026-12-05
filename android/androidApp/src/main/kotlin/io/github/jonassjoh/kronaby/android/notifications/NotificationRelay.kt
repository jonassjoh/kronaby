package io.github.jonassjoh.kronaby.android.notifications

import io.github.jonassjoh.kronaby.android.modules.feedback.sendWatchFeedback
import io.github.jonassjoh.kronaby.android.modules.feedback.sendWatchPattern
import io.github.jonassjoh.kronaby.core.connection.WatchCommandClient
import io.github.jonassjoh.kronaby.core.dial.HandAngles
import io.github.jonassjoh.kronaby.core.notifications.NotificationEvent
import io.github.jonassjoh.kronaby.core.notifications.NotificationPolicy
import io.github.jonassjoh.kronaby.core.notifications.NotificationSettings
import io.github.jonassjoh.kronaby.core.notifications.NotificationSkip
import io.github.jonassjoh.kronaby.core.profiles.ProfileNotifications
import io.github.jonassjoh.kronaby.core.protocol.VibrationPattern
import io.github.jonassjoh.kronaby.core.protocol.WatchCommand
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDateTime

/**
 * Captured notifications are ephemeral; this controller never connects a watch or queues a backlog. While the
 * watch is busy with another write, the newest notification waits for a few seconds instead of being dropped.
 * [log] gets reasons only, never anything about the notification or its app.
 */
class NotificationRelay(
    private val store: NotificationSettingsStore,
    ownPackage: String,
    private val scope: CoroutineScope,
    private val watch: () -> WatchCommandClient?,
    private val eligible: () -> Boolean,
    private val accessGranted: () -> Boolean,
    private val elapsedMillis: () -> Long,
    private val localTime: () -> LocalDateTime,
    private val phoneDnd: () -> Boolean,
    private val failed: (WatchCommandClient) -> Unit,
    ringingWithPermission: () -> Boolean = { false },
    private val showHands: suspend (HandAngles) -> Boolean = { false },
    private val restoreHands: suspend () -> Unit = {},
    private val log: (String) -> Unit = {},
    // With several watches connected, only the worn one may be meant to vibrate.
    private val worn: () -> Boolean = { true },
    // What the active button profile lets through.
    private val profile: () -> ProfileNotifications = { ProfileNotifications.ALL },
) {
    private val policy = NotificationPolicy(ownPackage)

    // Shared by all watch slots: the settings file is the same, so one edit applies to every watch.
    private val mutableSettings = sharedSettings ?: MutableStateFlow(store.load()).also { sharedSettings = it }
    val settings = mutableSettings.asStateFlow()
    private val mutableConnected = MutableStateFlow(false)
    val connected = mutableConnected.asStateFlow()
    private var job: Job? = null
    private var held: Job? = null
    private var heldKey: String? = null
    private var lastNote: String? = null
    private var lastNoteAt = 0L

    // Forwarded notifications that are reminded of while they stay on the phone, by notification key.
    private val reminders = linkedMapOf<String, Job>()
    private val calls = CallAlertRelay(
        scope,
        watch,
        { eligible() && job?.isActive != true && worn() && profile() != ProfileNotifications.NONE },
        ringingWithPermission,
        { settings.value },
        localTime,
        phoneDnd,
        elapsedMillis,
        failed,
    )
    val working get() = job?.isActive == true || calls.working

    fun callStateChanged(ringing: Boolean) = calls.changed(ringing)

    fun configure(settings: NotificationSettings) {
        store.save(settings)
        mutableSettings.value = settings
        cancelPending()
        cancelReminders()
    }

    private fun cancelReminders() {
        reminders.values.forEach { it.cancel() }
        reminders.clear()
    }

    fun listenerConnected(existing: List<NotificationEvent>) {
        cancelPending()
        policy.reset()
        existing.forEach(policy::remember)
        mutableConnected.value = true
    }

    fun listenerDisconnected() {
        mutableConnected.value = false
        cancelPending()
        cancelReminders()
        policy.reset()
    }

    fun removed(key: String) {
        policy.removed(key)
        reminders.remove(key)?.cancel()
        // Dismissed or read on the phone before the watch was free.
        if (key == heldKey) dropHeld()
    }

    fun cancelPending() {
        job?.cancel()
        dropHeld()
        calls.cancel()
    }

    private fun dropHeld() {
        held?.cancel()
        held = null
        heldKey = null
    }

    private fun free() = eligible() && !working

    /** The same reason is written once a minute at most, so a burst cannot push everything else out of the log. */
    private fun note(reason: String) {
        val now = elapsedMillis()
        if (reason == lastNote && now - lastNoteAt < NOTE_INTERVAL_MILLIS) return
        lastNote = reason
        lastNoteAt = now
        log("Notification from a selected app not forwarded: $reason")
    }

    private fun describe(skip: NotificationSkip, target: WatchCommandClient?): String = when (skip) {
        NotificationSkip.PHONE_DND -> "phone is in Do Not Disturb"

        NotificationSkip.QUIET_HOURS -> "quiet hours"

        NotificationSkip.SILENT -> "silent notification"

        NotificationSkip.TEXT_FILTER -> "text filter"

        NotificationSkip.TOO_SOON ->
            "less than ${NotificationPolicy.MIN_INTERVAL_MILLIS / MILLIS_PER_SECOND} s after the last one"

        NotificationSkip.NOT_READY -> when {
            target == null -> "watch not connected"
            !worn() -> "another watch is the worn one"
            profile() != ProfileNotifications.ALL -> "the watch profile in use lets no notifications through"
            !target.hasCommand(WatchCommand.VIBRATOR_START) -> "watch has no vibration command"
            !accessGranted() -> "notification access missing"
            else -> "Android has not connected the notification listener"
        }
    }

    fun posted(event: NotificationEvent) {
        val target = watch()
        val now = localTime()
        val pulses = policy.select(
            event,
            settings.value,
            elapsedMillis(),
            now.hour * 60 + now.minute,
            now.dayOfWeek.value,
            phoneDnd(),
            target != null && target.hasCommand(WatchCommand.VIBRATOR_START) && connected.value && accessGranted() &&
                worn() && profile() == ProfileNotifications.ALL,
        )
        if (pulses == null) {
            policy.skipped?.let { note(describe(it, target)) }
            return
        }
        if (target == null) return
        if (free()) {
            deliver(target, event, pulses)
            return
        }
        // One slot only: a newer notification replaces the one still waiting.
        dropHeld()
        heldKey = event.key
        val deadline = elapsedMillis() + HOLD_MILLIS
        held = scope.launch {
            var polls = 0
            while (!free()) {
                if (polls++ >= HOLD_MILLIS / HOLD_POLL_MILLIS || elapsedMillis() >= deadline) {
                    heldKey = null
                    note("watch stayed busy for ${HOLD_MILLIS / MILLIS_PER_SECOND} s")
                    return@launch
                }
                delay(HOLD_POLL_MILLIS)
            }
            heldKey = null
            if (watch() !== target || !connected.value || !accessGranted()) {
                note("watch connection changed while waiting")
                return@launch
            }
            log("Notification waited for the watch to finish another write")
            deliver(target, event, pulses)
        }
    }

    private fun deliver(target: WatchCommandClient, event: NotificationEvent, pulses: Int) {
        val hands = settings.value.handsFor(event.packageName, event.senders)
        val seconds = settings.value.handSeconds
        val pattern = settings.value.patterns[event.packageName]?.let(VibrationPattern::parse)
        log("Notification forwarded to the watch")
        remind(target, event, pulses)
        job = scope.launch {
            if (pattern != null) {
                sendWatchPattern(
                    target,
                    pattern,
                    eligible = { watch() === target && connected.value && accessGranted() && eligible() },
                    failed = { failed(target) },
                )
            } else {
                sendWatchFeedback(
                    target,
                    pulses,
                    eligible = {
                        val current = localTime()
                        watch() === target && connected.value && accessGranted() && eligible() &&
                            settings.value.apps[event.packageName] == pulses &&
                            settings.value.permits(
                                current.hour * 60 + current.minute,
                                current.dayOfWeek.value,
                                phoneDnd(),
                            )
                    },
                    failed = { failed(target) },
                )
            }
            if (hands == null || watch() !== target || !connected.value) return@launch
            var shown = false
            try {
                shown = showHands(hands.angles())
                if (shown) delay(seconds * MILLIS_PER_SECOND)
            } finally {
                if (shown) withContext(NonCancellable) { restoreHands() }
            }
        }
    }

    /**
     * Vibrates again while the notification stays on the phone. A round is left out, not postponed, when
     * forwarding would not happen at that moment (quiet hours, another watch worn, the watch busy).
     */
    private fun remind(target: WatchCommandClient, event: NotificationEvent, pulses: Int) {
        val minutes = settings.value.remindMinutes
        if (minutes == 0) return
        reminders.remove(event.key)?.cancel()
        if (reminders.size >= MAX_REMINDERS) reminders.remove(reminders.keys.first())?.cancel()
        val times = settings.value.remindTimes
        reminders[event.key] = scope.launch {
            repeat(times) {
                delay(minutes * MILLIS_PER_MINUTE)
                if (watch() !== target || !connected.value || !accessGranted()) return@launch
                val now = localTime()
                val wanted = settings.value.apps[event.packageName] != null && worn() &&
                    profile() == ProfileNotifications.ALL &&
                    settings.value.permits(now.hour * 60 + now.minute, now.dayOfWeek.value, phoneDnd())
                if (wanted && free()) {
                    log("Reminder of an unread notification sent to the watch")
                    sendWatchFeedback(
                        target,
                        pulses,
                        eligible = { watch() === target && connected.value && eligible() },
                        failed = { failed(target) },
                    )
                }
            }
        }
    }

    private companion object {
        const val MILLIS_PER_MINUTE = 60_000L
        const val MAX_REMINDERS = 8
        const val MILLIS_PER_SECOND = 1000L
        const val HOLD_MILLIS = 10_000L
        const val HOLD_POLL_MILLIS = 250L
        const val NOTE_INTERVAL_MILLIS = 60_000L
        var sharedSettings: MutableStateFlow<NotificationSettings>? = null
    }
}
