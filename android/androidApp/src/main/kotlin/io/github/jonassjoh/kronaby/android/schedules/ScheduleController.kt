package io.github.jonassjoh.kronaby.android.schedules

import io.github.jonassjoh.kronaby.android.R
import io.github.jonassjoh.kronaby.android.persistence.ModulePreferences
import io.github.jonassjoh.kronaby.core.connection.WatchCommandClient
import io.github.jonassjoh.kronaby.core.protocol.WatchCommand
import io.github.jonassjoh.kronaby.core.protocol.WatchProtocol
import io.github.jonassjoh.kronaby.core.schedules.MovingReminder
import io.github.jonassjoh.kronaby.core.schedules.WatchQuietHours
import io.github.jonassjoh.kronaby.core.schedules.WeeklyAlarm
import io.github.jonassjoh.kronaby.core.schedules.validAlarmSchedule
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class ScheduleState(
    val generation: Int = 0,
    val alarms: List<WeeklyAlarm> = emptyList(),
    val alarmsConfigured: Boolean = false,
    val reminder: MovingReminder = MovingReminder(),
    val reminderConfigured: Boolean = false,
    val canSetAlarms: Boolean = false,
    val canSetReminder: Boolean = false,
    val quietHours: WatchQuietHours = WatchQuietHours(),
    val quietConfigured: Boolean = false,
    val canSetQuietHours: Boolean = false,
    val mirrorPhoneDnd: Boolean = false,
    val mirrorPhoneAlarm: Boolean = false,
    // Mirroring was switched off and the phone's copy may still be in slot 8 until the watch takes the removal.
    val mirrorRemoving: Boolean = false,
    val followWatchAlarm: Boolean = false,
    val released: Set<ManagedSchedule> = ManagedSchedule.entries.toSet(),
    val busy: Boolean = false,
    val message: Int? = null,
) {
    fun manages(setting: ManagedSchedule): Boolean = setting !in released
}

/** The watch alarm that holds the copy of the phone's next alarm. */
internal const val MIRROR_ALARM_ID = WeeklyAlarm.MAX_ALARMS

/** Only explicit saves write schedules. Loading, binding and reconnecting never reconcile defaults. */
class ScheduleController(
    private val scope: CoroutineScope,
    private val eligible: () -> Boolean,
    private val failed: (WatchCommandClient) -> Unit,
    private val phoneDnd: () -> Boolean = { false },
    private val nextPhoneAlarm: () -> java.time.LocalDateTime? = { null },
    private val now: () -> java.time.LocalDateTime = { java.time.LocalDateTime.now() },
) {
    private var alarmMirrorJob: Job? = null
    private var alarmAheadJob: Job? = null
    private var mirrorJob: Job? = null
    private val mutableState = MutableStateFlow(ScheduleState())
    val state = mutableState.asStateFlow()
    val working get() = state.value.busy
    private var watch: WatchCommandClient? = null
    private var preferences: SchedulePreferences? = null
    private var watchKey: String? = null
    private var ready = false
    private var job: Job? = null
    private var operation = 0

    fun load(store: ModulePreferences?, deviceKey: String?) {
        if (deviceKey == watchKey && (store == null) == (preferences == null)) return
        disconnected()
        // A copy of the phone alarm waiting for the previous watch is not for this one.
        alarmMirrorJob?.cancel()
        alarmMirrorJob = null
        alarmAheadJob?.cancel()
        watch = null
        watchKey = deviceKey
        preferences = store?.let(::SchedulePreferences)
        val alarms = preferences?.alarms()
        mutableState.value = ScheduleState(
            generation = state.value.generation + 1,
            alarms = alarms.orEmpty(),
            alarmsConfigured = alarms != null && preferences?.alarmsConfigured() == true,
            reminder = preferences?.reminder() ?: MovingReminder(),
            reminderConfigured = preferences?.reminderConfigured() == true,
            quietHours = preferences?.quietHours() ?: WatchQuietHours(),
            quietConfigured = preferences?.quietConfigured() == true,
            mirrorPhoneDnd = preferences?.mirrorPhoneDnd() == true,
            mirrorPhoneAlarm = preferences?.mirrorPhoneAlarm() == true,
            mirrorRemoving = preferences?.mirrorRemoving() == true,
            followWatchAlarm = preferences?.followWatchAlarm() == true,
            released = preferences?.let { store ->
                ManagedSchedule.entries.filterNot(store::managed).toSet()
            } ?: ManagedSchedule.entries.toSet(),
            message = if (preferences != null && alarms == null) R.string.schedule_invalid_storage else null,
        )
    }

    fun bind(target: WatchCommandClient) {
        disconnected()
        watch = target
    }

    fun ready() {
        val target = watch ?: return
        ready = true
        mutableState.value = state.value.copy(
            canSetAlarms = supports(target, WatchCommand.ALARMS),
            canSetReminder = supports(target, WatchCommand.STILLNESS),
            canSetQuietHours = supports(target, WatchCommand.DO_NOT_DISTURB),
        )
        if (state.value.mirrorPhoneDnd) phoneDndChanged()
        if (state.value.mirrorPhoneAlarm) {
            phoneAlarmChanged()
        } else if (state.value.mirrorRemoving) {
            // Switched off while the watch was away (or the removal gave up): the copy still has to go. Released
            // alarms are never written, so their copy waits until they are managed again.
            if (state.value.manages(ManagedSchedule.ALARMS)) applyPhoneAlarm(null) else removed()
        }
    }

    /**
     * The phone's next alarm (Android only exposes the next one) is copied into watch alarm slot 8 for its
     * weekday and time, and updated or removed whenever Android's next alarm changes. An alarm a week or more away
     * is copied once it is less than a week away.
     */
    fun setMirrorPhoneAlarm(enabled: Boolean) {
        val store = preferences ?: return
        // Switched off with a copy on the watch: slot 8 stays the phone's until the watch has taken the removal.
        val removing = !enabled && (state.value.alarms.any { it.id == MIRROR_ALARM_ID } || working)
        runCatching {
            store.saveMirrorPhoneAlarm(enabled)
            store.saveMirrorRemoving(removing)
        }
        mutableState.value = state.value.copy(mirrorPhoneAlarm = enabled, mirrorRemoving = removing)
        if (enabled) phoneAlarmChanged() else applyPhoneAlarm(null)
    }

    fun setFollowWatchAlarm(enabled: Boolean) {
        val store = preferences ?: return
        runCatching { store.saveFollowWatchAlarm(enabled) }
        mutableState.value = state.value.copy(followWatchAlarm = enabled)
    }

    fun phoneAlarmChanged() {
        if (state.value.mirrorPhoneAlarm) applyPhoneAlarm(nextPhoneAlarm())
    }

    /**
     * How long the watch still rings its copy of the phone alarm (both rounds and the pause between them), 0 when
     * it is not ringing it now.
     */
    fun mirroredAlarmRingingMillis(): Long = if (state.value.mirrorPhoneAlarm) ringingMillis(null) else 0

    /**
     * Puts [next] (or, when null, nothing) into slot 8 and leaves the other alarms as they are then. A job for an
     * earlier [next] is dropped, also when nothing has to be written now.
     */
    private fun applyPhoneAlarm(next: java.time.LocalDateTime?) {
        alarmMirrorJob?.cancel()
        alarmMirrorJob = null
        alarmAheadJob?.cancel()
        val mirroring = state.value.mirrorPhoneAlarm
        // Copied as a weekly alarm for its weekday, an alarm a week or more away would ring a week early.
        val near = next?.takeIf(::withinAWeek)
        if (next != null && near == null) {
            alarmAheadJob = scope.launch {
                // Android reports nothing when the alarm comes within the week, so that is looked for while
                // connected; the next connection asks again anyway.
                while (ready && !withinAWeek(next)) delay(MIRROR_AHEAD_CHECK_MILLIS)
                if (ready) phoneAlarmChanged()
            }
        }
        val mirrored = near?.let {
            WeeklyAlarm(MIRROR_ALARM_ID, it.hour * 60 + it.minute, 1 shl it.dayOfWeek.value)
        }

        // Built from the alarms of now: a watch profile may have put in its own while this waited.
        fun wanted() = (state.value.alarms.filterNot { it.id == MIRROR_ALARM_ID } + listOfNotNull(mirrored))
            .sortedBy { it.id }
        // Nothing to write, unless a write is on its way: what lands may still hold an older copy.
        if (!working && wanted() == state.value.alarms) {
            removed()
            return
        }
        alarmMirrorJob = scope.launch {
            // Until the watch has it, while connected: a write that is refused (watch busy) is tried again. One that
            // was taken but did not change the list (storage failed) is not repeated more than a few times.
            var written = 0
            repeat(MIRROR_ATTEMPTS) {
                // Mirroring switched on or off meanwhile: that started a job of its own.
                if (!ready || !state.value.canSetAlarms || state.value.mirrorPhoneAlarm != mirroring) return@launch
                // A removal that has landed is done: slot 8 is an alarm like the others from then on.
                if (!mirroring && !state.value.mirrorRemoving) return@launch
                if (working) {
                    delay(MIRROR_RETRY_MILLIS)
                    return@repeat
                }
                val now = wanted()
                if (now == state.value.alarms) {
                    removed()
                    return@launch
                }
                // Not over the copy the watch is ringing now (checked again: the watch may have been busy until then).
                val ringing = ringingMillis(next)
                if (ringing > 0) {
                    delay(ringing)
                    return@repeat
                }
                if (written >= MIRROR_WRITES) return@launch
                if (saveAlarms(now)) written++
                delay(MIRROR_RETRY_MILLIS)
            }
        }
    }

    private fun withinAWeek(alarm: java.time.LocalDateTime): Boolean = alarm.isBefore(now().plusDays(MIRROR_AHEAD_DAYS))

    // Slot 8 holds no copy any more: once mirroring is off, it is an alarm like the others.
    private fun removed() {
        if (!state.value.mirrorRemoving || state.value.alarms.any { it.id == MIRROR_ALARM_ID }) return
        runCatching { preferences?.saveMirrorRemoving(false) }
        mutableState.value = state.value.copy(mirrorRemoving = false)
    }

    /**
     * Android reports a new next alarm at the very moment the current one goes off, which is when the watch starts
     * the copy of it. Writing the alarm list then replaces the alarm the watch is ringing, so the write waits until
     * the watch has finished (it gives up after about 105 s), but never past the next alarm.
     */
    private fun ringingMillis(next: java.time.LocalDateTime?): Long {
        val current = state.value.alarms.firstOrNull { it.id == MIRROR_ALARM_ID && it.enabled } ?: return 0
        val time = now()
        if (current.weekdayMask and (1 shl time.dayOfWeek.value) == 0) return 0
        val started = time.toLocalDate().atStartOfDay().plusMinutes(current.minuteOfDay.toLong())
        val until = started.plusSeconds(RING_SECONDS)
        // The watch's clock may be a little ahead of the phone's.
        if (time.isBefore(started.minusSeconds(RING_LEAD_SECONDS)) || !time.isBefore(until)) return 0
        val latest = next?.minusSeconds(RING_LEAD_SECONDS)?.takeIf { it.isBefore(until) } ?: until
        return java.time.Duration.between(time, latest).toMillis().coerceAtLeast(0)
    }

    /**
     * Mirror the phone's Do Not Disturb to the watch: phone DND on → watch quiet hours 00:00–23:59, phone DND off →
     * the saved quiet hours (or off). Mirror writes are transient; the saved quiet hours are never changed by them.
     */
    fun setMirrorPhoneDnd(enabled: Boolean) {
        val store = preferences ?: return
        try {
            store.saveMirrorPhoneDnd(enabled)
        } catch (_: Exception) {
            mutableState.value = state.value.copy(message = R.string.schedule_release_failed)
            return
        }
        mutableState.value = state.value.copy(mirrorPhoneDnd = enabled)
        if (state.value.manages(ManagedSchedule.QUIET_HOURS)) mirror(if (enabled) phoneDnd() else false)
    }

    fun phoneDndChanged() {
        if (state.value.mirrorPhoneDnd && state.value.manages(ManagedSchedule.QUIET_HOURS)) mirror(phoneDnd())
    }

    private fun mirror(phoneActive: Boolean) {
        val value = when {
            phoneActive -> WatchQuietHours(true, 0, ALL_DAY_END)
            state.value.quietConfigured -> state.value.quietHours
            else -> WatchQuietHours(false)
        }
        mirrorJob?.cancel()
        mirrorJob = scope.launch {
            // Another watch operation may be running; try again shortly instead of dropping the change.
            repeat(MIRROR_ATTEMPTS) {
                if (!state.value.canSetQuietHours) return@launch
                if (write(WatchCommand.DO_NOT_DISTURB, value::packet, {}, { it }, announce = false)) return@launch
                delay(MIRROR_RETRY_MILLIS)
            }
        }
    }

    fun disconnected() {
        operation++
        val wasWorking = working
        ready = false
        job?.cancel()
        mutableState.value = state.value.copy(
            busy = false,
            canSetAlarms = false,
            canSetReminder = false,
            canSetQuietHours = false,
            message = if (wasWorking) R.string.schedule_write_uncertain else state.value.message,
        )
    }

    fun clearMessage() {
        mutableState.value = state.value.copy(message = null)
    }

    fun saveAlarms(alarms: List<WeeklyAlarm>): Boolean {
        val snapshot = alarms.toList()
        if (!validAlarmSchedule(snapshot)) {
            mutableState.value = state.value.copy(message = R.string.alarm_invalid)
            return false
        }
        return write(
            WatchCommand.ALARMS,
            { WatchProtocol.alarms(it, snapshot) },
            { it.saveAlarms(snapshot) },
            {
                it.copy(
                    alarms = snapshot,
                    alarmsConfigured = true,
                    released = it.released - ManagedSchedule.ALARMS,
                    mirrorRemoving = it.mirrorRemoving && snapshot.any { alarm -> alarm.id == MIRROR_ALARM_ID },
                )
            },
        )
    }

    fun saveReminder(reminder: MovingReminder): Boolean = write(
        WatchCommand.STILLNESS,
        { WatchProtocol.stillness(it, reminder) },
        { it.saveReminder(reminder) },
        { it.copy(reminder = reminder, reminderConfigured = true, released = it.released - ManagedSchedule.REMINDER) },
    )

    fun saveQuietHours(value: WatchQuietHours): Boolean {
        if (!value.valid) {
            mutableState.value = state.value.copy(message = R.string.notification_quiet_invalid)
            return false
        }
        return write(
            WatchCommand.DO_NOT_DISTURB,
            value::packet,
            { it.saveQuietHours(value) },
            {
                it.copy(
                    quietHours = value,
                    quietConfigured = true,
                    released = it.released - ManagedSchedule.QUIET_HOURS,
                )
            },
        )
    }

    /** Stops this app from writing the setting; the saved choices are kept for when it is managed again. */
    fun release(setting: ManagedSchedule): Boolean {
        val store = preferences ?: return false
        if (working) return false
        // Released alarms are never written, so the phone's alarm is no longer copied either. Nothing is written
        // for that: a copy on the watch stays the phone's until the alarms are managed and saved again.
        val alarmsReleased = setting == ManagedSchedule.ALARMS
        val mirrorEnds = alarmsReleased && state.value.mirrorPhoneAlarm
        val removing = state.value.mirrorRemoving ||
            (mirrorEnds && state.value.alarms.any { it.id == MIRROR_ALARM_ID })
        try {
            if (alarmsReleased) store.releaseAlarms(removing) else store.saveManaged(setting, false)
        } catch (_: Exception) {
            mutableState.value = state.value.copy(message = R.string.schedule_release_failed)
            return false
        }
        if (alarmsReleased) {
            alarmMirrorJob?.cancel()
            alarmMirrorJob = null
            alarmAheadJob?.cancel()
        }
        mutableState.value = state.value.copy(
            released = state.value.released + setting,
            mirrorPhoneAlarm = state.value.mirrorPhoneAlarm && !mirrorEnds,
            mirrorRemoving = removing,
            message = if (mirrorEnds) R.string.alarm_mirror_released else R.string.schedule_sent,
        )
        return true
    }

    private fun write(
        command: WatchCommand,
        encode: (Int) -> ByteArray,
        persist: (SchedulePreferences) -> Unit,
        accept: (ScheduleState) -> ScheduleState,
        announce: Boolean = true,
    ): Boolean {
        val target = watch ?: return false
        val store = preferences ?: return false
        if (!ready || working || !eligible() || !supports(target, command)) return false
        val generation = state.value.generation
        val token = ++operation
        mutableState.value = state.value.copy(busy = true, message = null)
        job = scope.launch {
            var sent = false
            try {
                if (watch !== target || token != operation || !ready || !eligible()) return@launch
                target.send(command, encode)
                sent = true
                if (watch !== target || token != operation || !ready || preferences !== store) return@launch
                persist(store)
                mutableState.value = accept(state.value).let {
                    if (announce) it.copy(message = R.string.schedule_sent) else it
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (watch === target && token == operation && state.value.generation == generation) {
                    mutableState.value = state.value.copy(
                        message = if (sent) R.string.schedule_storage_failed else R.string.schedule_write_uncertain,
                    )
                    if (!sent) failed(target)
                }
            } finally {
                if (token == operation && state.value.generation == generation) {
                    mutableState.value = state.value.copy(busy = false)
                }
            }
        }
        return true
    }

    // Watches with a display use show_view; these packets belong to the hybrid (hands-only) path.
    private fun supports(target: WatchCommandClient, command: WatchCommand): Boolean =
        target.hasCommand(command) && !target.hasCommand(WatchCommand.SHOW_VIEW)

    private companion object {
        const val ALL_DAY_END = 23 * 60 + 59

        // About ten minutes of a busy watch before a mirror (phone alarm, Do Not Disturb) waits for the next
        // connection.
        const val MIRROR_ATTEMPTS = 400

        // Writes the watch took that did not change the list (storage failed): not repeated beyond this.
        const val MIRROR_WRITES = 3
        const val MIRROR_RETRY_MILLIS = 1500L
        const val MIRROR_AHEAD_DAYS = 7L

        // Counted in the time the phone is awake, so a sleeping phone looks later; a week leaves room for that.
        const val MIRROR_AHEAD_CHECK_MILLIS = 60 * 60_000L
        const val RING_SECONDS = 150L
        const val RING_LEAD_SECONDS = 30L
    }
}
