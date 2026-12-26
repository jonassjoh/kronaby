package io.github.jonassjoh.kronaby.android.notifications

import io.github.jonassjoh.kronaby.android.modules.feedback.sendWatchPattern
import io.github.jonassjoh.kronaby.android.modules.feedback.sendWatchPulses
import io.github.jonassjoh.kronaby.core.connection.WatchCommandClient
import io.github.jonassjoh.kronaby.core.dial.HandAngles
import io.github.jonassjoh.kronaby.core.notifications.HandTarget
import io.github.jonassjoh.kronaby.core.notifications.NotificationEvent
import io.github.jonassjoh.kronaby.core.notifications.NotificationPolicy
import io.github.jonassjoh.kronaby.core.notifications.NotificationSettings
import io.github.jonassjoh.kronaby.core.notifications.NotificationSkip
import io.github.jonassjoh.kronaby.core.profiles.ProfileNotifications
import io.github.jonassjoh.kronaby.core.protocol.VibrationPattern
import io.github.jonassjoh.kronaby.core.protocol.WatchCommand
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.LocalDateTime

/** What became of a notification from a selected app. */
enum class NotificationResult {
    FORWARDED,
    FORWARDING_OFF,
    PAUSED,
    PHONE_DND,
    QUIET_HOURS,
    PHONE_IN_USE,
    SILENT,
    TEXT_FILTER,
    TOO_SOON,
    NOT_CONNECTED,
    NOT_WORN,
    WATCH_PROFILE,
    NO_VIBRATION,
    NO_ACCESS,
    NO_LISTENER,
    WATCH_BUSY,
    CONNECTION_CHANGED,
}

/**
 * The last notification of a selected app: when it came and what became of it, with the user's own rule that moved
 * the minute hand. Nothing of the notification itself; held in memory only.
 */
data class NotificationOutcome(val result: NotificationResult, val atMillis: Long, val rule: String? = null)

/**
 * Captured notifications are ephemeral; this controller never connects a watch or queues a backlog. While the
 * watch is busy with another write, the newest notification waits for a few seconds instead of being dropped.
 * Hands that an earlier notification still shows are no such write: the newer one replaces them.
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
    // The phone's screen is on and unlocked.
    private val phoneInUse: () -> Boolean = { false },
    // Wall clock, for a pause and for when a notification came.
    private val epochMillis: () -> Long = System::currentTimeMillis,
    // The ringing caller's number, where Android reports it.
    callerNumber: () -> String? = { null },
    // The watch's session is ready. One that lost its link stays the session until the next connection.
    private val watchReady: () -> Boolean = { true },
    // A press on the watch waits for it: whatever is still to be sent comes after the press.
    private val pressWaiting: () -> Boolean = { false },
) {
    private val policy = NotificationPolicy(ownPackage)

    // Shared by all watch slots: the settings file is the same, so one edit applies to every watch.
    private val mutableSettings = sharedSettings ?: MutableStateFlow(store.load()).also { sharedSettings = it }
    val settings = mutableSettings.asStateFlow()
    private val mutableConnected = MutableStateFlow(false)
    val connected = mutableConnected.asStateFlow()
    private val mutableOutcomes = MutableStateFlow<Map<String, NotificationOutcome>>(emptyMap())

    /** Per selected app, what became of its last notification. */
    val outcomes = mutableOutcomes.asStateFlow()

    // The newest notification or test: its pulses, then its hands.
    private var job: Job? = null
    private var held: Job? = null
    private var heldKey: String? = null

    // A test that waits for the watch to finish another write.
    private var heldTest: Job? = null
    private var lastNote: String? = null
    private var lastNoteAt = 0L

    // Notifications and calls show their hands as one display owner, so one of them putting the dial back would
    // take the other's hands with it. Whoever showed last puts it back: [holder] is the notification or test whose
    // hands are on the dial, [callShown] says a ringing call's are; while those show, a notification only pulses.
    // Hand writes take turns, so that hands never go out while the dial is still being put back.
    private val handWrites = Mutex()
    private var holder: Job? = null
    private var callShown = false

    // The notification or test that a press on the watch took the hands from ([endHands]).
    private var endedByPress: Job? = null

    // Forwarded notifications that are reminded of while they stay on the phone, by notification key.
    private val reminders = linkedMapOf<String, Job>()

    // A reminder round is vibrating; it takes the watch like a notification's pulses do.
    private var roundPulsing = false
    private val calls = CallAlertRelay(
        scope,
        watch,
        { eligible() && !pulsing && !handWrites.isLocked && worn() && profile() != ProfileNotifications.NONE },
        ringingWithPermission,
        { settings.value },
        localTime,
        phoneDnd,
        elapsedMillis,
        failed,
        epochMillis,
        ::showCallHands,
        ::restoreCallHands,
        callerNumber,
        ::callRuleFor,
    )

    /** Pulses or the hands write of a notification, test or reminder are under way; shown hands do not count. */
    private val pulsing get() = roundPulsing || job.let { it != null && it.isActive && it !== holder }

    /**
     * Notification work is under way, shown hands included: the rest of the app leaves the watch alone meanwhile.
     * The next notification, call or test waits only for pulses and hand writes ([free]).
     */
    val working get() = roundPulsing || job?.isActive == true || holder != null || handWrites.isLocked || calls.working

    fun callStateChanged(ringing: Boolean) = calls.changed(ringing)

    /** The caller as the phone app's call notification names it; forgotten with that notification. */
    fun callerNamed(key: String, names: List<String>) = calls.named(key, names)

    val paused: Boolean get() = settings.value.paused(epochMillis())

    /** Nothing is forwarded for [minutes]: no notifications, no call pulses, no reminders. */
    fun pause(minutes: Int) {
        configure(settings.value.copy(pausedUntil = epochMillis() + minutes * MILLIS_PER_MINUTE))
        log("Notification forwarding paused for $minutes min")
    }

    fun resume() {
        if (settings.value.pausedUntil == 0L) return
        configure(settings.value.copy(pausedUntil = 0))
        log("Notification forwarding resumed")
    }

    /**
     * Sends an app's vibration and hands once, as a notification of it would arrive, whatever Do Not Disturb, quiet
     * hours or a pause say. [minute] is a rule's minute hand; without one the app's own. While the watch is busy
     * with another write the test waits, like a notification does. When nothing was sent, [refused] gets the reason
     * (not connected, no vibration, or busy), which can be seconds after the tap, and the log one line.
     */
    fun test(packageName: String, minute: Int? = null, refused: (NotificationResult) -> Unit = {}) {
        if (packageName !in settings.value.apps) return
        // One slot, like the notification that waits: another tap replaces a test still waiting.
        heldTest?.cancel()
        val deadline = elapsedMillis() + HOLD_MILLIS
        heldTest = scope.launch {
            fun refuse(result: NotificationResult, reason: String? = describe(result)) {
                log("Test not sent to the watch: $reason")
                refused(result)
            }
            // A watch that is away is not waited for.
            val free = waitUntilFree(deadline) { unreachable(watch()) != null }
            val target = watch()
            val obstacle = unreachable(target) ?: NotificationResult.WATCH_BUSY.takeUnless { free }
            if (target == null || obstacle != null) {
                refuse(obstacle ?: NotificationResult.NOT_CONNECTED)
                return@launch
            }
            // The app as it is set by now; taken off the list during the wait, there is nothing to test.
            val number = settings.value.apps[packageName] ?: return@launch
            // An app that only pulses is tested without hands.
            val hands = HandTarget(number, minute ?: settings.value.hands[packageName]?.minute)
                .takeIf { packageName !in settings.value.handsOff }
            job = scope.launch {
                send(
                    target,
                    packageName,
                    number,
                    hands,
                    wanted = { watch() === target && eligible() },
                    written = { log("Test sent to the watch") },
                    dropped = { writeFailed ->
                        if (writeFailed) {
                            refuse(NotificationResult.NOT_CONNECTED, "the write to the watch failed")
                        } else {
                            refuse(NotificationResult.WATCH_BUSY, "the watch became busy before the write")
                        }
                    },
                )
            }
        }
    }

    /** Why a test cannot go to [target] however long it waits; null when only a busy watch can stand in its way. */
    private fun unreachable(target: WatchCommandClient?): NotificationResult? = when {
        target == null || !watchReady() -> NotificationResult.NOT_CONNECTED
        !target.hasCommand(WatchCommand.VIBRATOR_START) -> NotificationResult.NO_VIBRATION
        else -> null
    }

    /**
     * Waits while the watch is busy with another write, until [deadline] at most. False when it stayed busy, or
     * when [pointless] says there is nothing to wait for any more.
     */
    private suspend fun waitUntilFree(deadline: Long, pointless: () -> Boolean = { false }): Boolean {
        var polls = 0
        while (!free()) {
            if (pointless() || polls++ >= HOLD_MILLIS / HOLD_POLL_MILLIS || elapsedMillis() >= deadline) return false
            delay(HOLD_POLL_MILLIS)
        }
        return true
    }

    fun configure(settings: NotificationSettings) {
        val before = mutableSettings.value
        // A text field that only loses the focus saves, too: without a change, pending work goes on.
        if (settings == before) return
        store.save(settings)
        mutableSettings.value = settings
        cancelPending()
        // Reminders of unread notifications go on, each round by the settings of then, unless they were changed
        // themselves.
        if (before.remindMinutes != settings.remindMinutes || before.remindTimes != settings.remindTimes) {
            cancelReminders()
        }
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
        calls.forgotten(key)
        policy.removed(key)
        reminders.remove(key)?.cancel()
        // Dismissed or read on the phone before the watch was free.
        if (key == heldKey) dropHeld()
    }

    fun cancelPending() {
        job?.cancel()
        holder?.cancel()
        dropHeld()
        calls.cancel()
    }

    /**
     * A press on the watch: hands on the dial go back now, and pulses under way are not followed by any. A ringing
     * call keeps its hands, they hold up no action.
     */
    fun endHands() {
        endedByPress = job
        holder?.cancel()
    }

    private fun dropHeld() {
        held?.cancel()
        held = null
        heldKey = null
    }

    /** No press waits and nothing writes to the watch: no other feature, no pulses or hands write of ours. */
    private fun free() = !pressWaiting() && eligible() && !pulsing && !handWrites.isLocked && !calls.working

    private fun inUseSkips() = settings.value.skipWhilePhoneInUse && phoneInUse()

    /** The same reason is written once a minute at most, so a burst cannot push everything else out of the log. */
    private fun note(reason: String) {
        val now = elapsedMillis()
        if (reason == lastNote && now - lastNoteAt < NOTE_INTERVAL_MILLIS) return
        lastNote = reason
        lastNoteAt = now
        log("Notification from a selected app not forwarded: $reason")
    }

    private fun result(skip: NotificationSkip, target: WatchCommandClient?): NotificationResult = when (skip) {
        NotificationSkip.FORWARDING_OFF -> NotificationResult.FORWARDING_OFF

        NotificationSkip.PAUSED -> NotificationResult.PAUSED

        NotificationSkip.PHONE_DND -> NotificationResult.PHONE_DND

        NotificationSkip.QUIET_HOURS -> NotificationResult.QUIET_HOURS

        NotificationSkip.PHONE_IN_USE -> NotificationResult.PHONE_IN_USE

        NotificationSkip.SILENT -> NotificationResult.SILENT

        NotificationSkip.TEXT_FILTER -> NotificationResult.TEXT_FILTER

        NotificationSkip.TOO_SOON -> NotificationResult.TOO_SOON

        NotificationSkip.NOT_READY -> when {
            target == null || !watchReady() -> NotificationResult.NOT_CONNECTED
            !worn() -> NotificationResult.NOT_WORN
            profile() != ProfileNotifications.ALL -> NotificationResult.WATCH_PROFILE
            !target.hasCommand(WatchCommand.VIBRATOR_START) -> NotificationResult.NO_VIBRATION
            !accessGranted() -> NotificationResult.NO_ACCESS
            else -> NotificationResult.NO_LISTENER
        }
    }

    /** The reason for the log; null for what needs no line there. */
    private fun describe(result: NotificationResult): String? = when (result) {
        NotificationResult.FORWARDED, NotificationResult.FORWARDING_OFF -> null

        NotificationResult.PAUSED -> "forwarding is paused"

        NotificationResult.PHONE_DND -> "phone is in Do Not Disturb"

        NotificationResult.QUIET_HOURS -> "quiet hours"

        NotificationResult.PHONE_IN_USE -> "phone is in use"

        NotificationResult.SILENT -> "silent notification"

        NotificationResult.TEXT_FILTER -> "text filter"

        NotificationResult.TOO_SOON ->
            "less than ${NotificationPolicy.MIN_INTERVAL_MILLIS / MILLIS_PER_SECOND} s after the last one"

        NotificationResult.NOT_CONNECTED -> "watch not connected"

        NotificationResult.NOT_WORN -> "another watch is the worn one"

        NotificationResult.WATCH_PROFILE -> "the watch profile in use lets no notifications through"

        NotificationResult.NO_VIBRATION -> "watch has no vibration command"

        NotificationResult.NO_ACCESS -> "notification access missing"

        NotificationResult.NO_LISTENER -> "Android has not connected the notification listener"

        NotificationResult.WATCH_BUSY -> "watch stayed busy for ${HOLD_MILLIS / MILLIS_PER_SECOND} s"

        NotificationResult.CONNECTION_CHANGED -> "watch connection changed while waiting"
    }

    /** Remembers what became of the app's notification and writes the reason to the log. */
    private fun record(
        event: NotificationEvent,
        result: NotificationResult,
        rule: String? = null,
        reason: String? = describe(result),
    ) {
        mutableOutcomes.value =
            (outcomes.value + (event.packageName to NotificationOutcome(result, epochMillis(), rule)))
                .filterKeys { it in settings.value.apps }
        reason?.let(::note)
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
            inUseSkips(),
            paused,
        )
        if (pulses == null) {
            policy.skipped?.let { record(event, result(it, target)) }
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
            val free = waitUntilFree(deadline)
            heldKey = null
            if (!free) {
                record(event, NotificationResult.WATCH_BUSY)
                return@launch
            }
            if (watch() !== target || !connected.value || !accessGranted()) {
                record(event, NotificationResult.CONNECTION_CHANGED)
                return@launch
            }
            if (inUseSkips()) {
                record(event, NotificationResult.PHONE_IN_USE, reason = "phone came into use while waiting")
                return@launch
            }
            log("Notification waited for the watch to finish another write")
            deliver(target, event, pulses)
        }
    }

    /** The rule that fits a notification of [app] with these names and this text. */
    fun ruleFor(app: String, names: List<String>, text: String): String? = settings.value.ruleFor(app, names, text)

    /** [ruleFor] for the call rules and the names of a caller. */
    fun callRuleFor(caller: List<String>): String? = settings.value.callRuleFor(caller)

    private fun deliver(target: WatchCommandClient, event: NotificationEvent, pulses: Int) {
        job = scope.launch {
            val rule = ruleFor(event.packageName, event.senders, event.body)
            send(
                target,
                event.packageName,
                pulses,
                settings.value.handsWith(event.packageName, rule),
                wanted = {
                    val current = localTime()
                    watch() === target && connected.value && accessGranted() && eligible() &&
                        settings.value.permits(
                            current.hour * 60 + current.minute,
                            current.dayOfWeek.value,
                            phoneDnd(),
                            epochMillis(),
                        )
                },
                // Forwarded is said only now: the write can fail, or come too late to be wanted.
                written = {
                    log("Notification forwarded to the watch")
                    record(event, NotificationResult.FORWARDED, rule)
                    remind(event)
                },
                dropped = { writeFailed ->
                    if (writeFailed) {
                        record(event, NotificationResult.NOT_CONNECTED, reason = "the write to the watch failed")
                    } else {
                        val reason = "the watch or the settings changed before the write"
                        record(event, NotificationResult.CONNECTION_CHANGED, reason = reason)
                    }
                },
            )
        }
    }

    /**
     * The app's pattern or pulses, then its hands for as long as they are to show. [written] is told as soon as the
     * watch has taken the first write; [dropped] when it took none, because the write failed (true) or because the
     * pulses were no longer [wanted].
     */
    private suspend fun send(
        target: WatchCommandClient,
        packageName: String,
        pulses: Int,
        hands: HandTarget?,
        wanted: () -> Boolean,
        written: () -> Unit,
        dropped: (writeFailed: Boolean) -> Unit,
    ) {
        val seconds = settings.value.handSeconds
        val pattern = settings.value.patterns[packageName]?.let(VibrationPattern::parse)
        var taken = false
        val reporting = object : WatchCommandClient by target {
            override suspend fun send(command: WatchCommand, encode: (Int) -> ByteArray) {
                target.send(command, encode)
                if (!taken) {
                    taken = true
                    written()
                }
            }
        }
        val sent = if (pattern != null) {
            sendWatchPattern(reporting, pattern, eligible = wanted, failed = { failed(target) })
        } else {
            sendWatchPulses(
                reporting,
                pulses,
                eligible = { wanted() && settings.value.apps[packageName] == pulses },
                failed = { failed(target) },
            )
        }
        if (!taken) dropped(!sent)
        // No hands for what did not reach the watch, nor after a write that ended the connection.
        if (!taken || !sent || hands == null || watch() !== target) return
        val sender = currentCoroutineContext().job
        try {
            // Cancelling a GATT write half way closes the link (see WatchFeedback), so a stop takes effect after it.
            withContext(NonCancellable) {
                handWrites.withLock {
                    if (endedByPress !== sender && !callShown && shows(target, hands.angles())) {
                        // Hands shown before end here without the dial going back: that is this one's part now.
                        val earlier = holder
                        holder = sender
                        earlier?.cancel()
                    }
                }
            }
            if (holder === sender && endedByPress !== sender) delay(seconds * MILLIS_PER_SECOND)
        } finally {
            if (holder === sender) {
                withContext(NonCancellable) {
                    handWrites.withLock {
                        // Still the last one to have shown hands once the lock is free.
                        if (holder === sender) {
                            holder = null
                            putBack(target)
                        }
                    }
                }
            }
        }
    }

    /**
     * The hands of a ringing call. They take the place of a notification's and stay until [restoreCallHands],
     * whatever is forwarded meanwhile.
     */
    private suspend fun showCallHands(angles: HandAngles): Boolean = handWrites.withLock {
        showHands(angles).also { shown ->
            if (shown) {
                callShown = true
                // The notification whose hands these replace no longer puts the dial back: the call does.
                val earlier = holder
                holder = null
                earlier?.cancel()
            }
        }
    }

    private suspend fun restoreCallHands() = handWrites.withLock {
        callShown = false
        restoreHands()
    }

    /** Writes the hands; false when they are not on the dial. A failed write ends the connection, like a pulse's. */
    private suspend fun shows(target: WatchCommandClient, angles: HandAngles): Boolean = try {
        showHands(angles)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        failed(target)
        false
    }

    /** Puts the dial back after the hands; a failed write ends the connection. */
    private suspend fun putBack(target: WatchCommandClient) {
        try {
            restoreHands()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed(target)
        }
    }

    /**
     * Vibrates again while the notification stays on the phone. A round is left out, not postponed, when
     * forwarding would not happen at that moment (quiet hours, another watch worn, the watch busy or away). It
     * goes to the watch as it is connected then, with the app's number of then.
     */
    private fun remind(event: NotificationEvent) {
        val minutes = settings.value.remindMinutes
        if (minutes == 0) return
        reminders.remove(event.key)?.cancel()
        if (reminders.size >= MAX_REMINDERS) reminders.remove(reminders.keys.first())?.cancel()
        val times = settings.value.remindTimes
        reminders[event.key] = scope.launch {
            repeat(times) {
                delay(minutes * MILLIS_PER_MINUTE)
                if (!connected.value || !accessGranted()) return@launch
                // An app taken off the list is not reminded of any more.
                val pulses = settings.value.apps[event.packageName] ?: return@launch
                // Every connection is a new session, so the one the notification went to may be gone by now.
                val target = watch() ?: return@repeat
                val now = localTime()
                val wanted = worn() && profile() == ProfileNotifications.ALL && !inUseSkips() &&
                    settings.value.permits(now.hour * 60 + now.minute, now.dayOfWeek.value, phoneDnd(), epochMillis())
                if (wanted && free()) {
                    log("Reminder of an unread notification sent to the watch")
                    roundPulsing = true
                    try {
                        sendWatchPulses(
                            target,
                            pulses,
                            eligible = { watch() === target && connected.value && eligible() },
                            failed = { failed(target) },
                        )
                    } finally {
                        roundPulsing = false
                    }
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
