package io.github.jonassjoh.kronaby.android.schedules

import io.github.jonassjoh.kronaby.android.persistence.ModuleConfiguration
import io.github.jonassjoh.kronaby.android.persistence.ModulePreferences
import io.github.jonassjoh.kronaby.core.schedules.AlarmScheduleCodec
import io.github.jonassjoh.kronaby.core.schedules.MovingReminder
import io.github.jonassjoh.kronaby.core.schedules.WatchQuietHours
import io.github.jonassjoh.kronaby.core.schedules.WeeklyAlarm

/** A schedule this app can leave to another app, such as the official one, by never writing it. */
enum class ManagedSchedule(internal val key: String) {
    ALARMS("schedule.alarms.managed"),
    REMINDER("schedule.moving.managed"),
    QUIET_HOURS("schedule.quiet.managed"),
}

class SchedulePreferences(private val store: ModulePreferences) {
    fun managed(setting: ManagedSchedule): Boolean = store.boolean(setting.key, false)

    fun saveManaged(setting: ManagedSchedule, managed: Boolean) {
        store.edit(durable = true) { it.boolean(setting.key, managed) }
    }

    /**
     * Leaves the alarms to another app, which also ends the copying of the phone's alarm. With [removing], slot 8
     * stays the phone's until its copy is removed.
     */
    fun releaseAlarms(removing: Boolean) {
        store.edit(durable = true) {
            it.boolean(ManagedSchedule.ALARMS.key, false)
            it.boolean(ALARM_MIRROR, false)
            it.boolean(ALARM_MIRROR_REMOVING, removing)
        }
    }

    fun alarms(): List<WeeklyAlarm>? =
        AlarmScheduleCodec.decode(store.string(ALARMS, if (alarmsConfigured()) "" else "1;"))
    fun alarmsConfigured(): Boolean = store.boolean(ALARM_CONFIGURED)
    fun reminder() = MovingReminder(store.boolean(MOVING))
    fun reminderConfigured(): Boolean = store.boolean(MOVING_CONFIGURED)
    fun quietHours(): WatchQuietHours = WatchQuietHours(
        store.boolean(QUIET_ENABLED),
        store.integer(QUIET_START, 22 * 60),
        store.integer(QUIET_END, 6 * 60),
    ).takeIf { it.valid } ?: WatchQuietHours()
    fun quietConfigured(): Boolean = store.boolean(QUIET_CONFIGURED) && WatchQuietHours(
        store.boolean(QUIET_ENABLED),
        store.integer(QUIET_START, -1),
        store.integer(QUIET_END, -1),
    ).valid

    fun saveQuietHours(value: WatchQuietHours) {
        require(value.valid)
        store.edit(durable = true) {
            it.boolean(QUIET_ENABLED, value.enabled)
            it.integer(QUIET_START, value.startMinute)
            it.integer(QUIET_END, value.endMinute)
            it.boolean(QUIET_CONFIGURED, true)
            it.boolean(ManagedSchedule.QUIET_HOURS.key, true)
        }
    }

    fun mirrorPhoneDnd(): Boolean = store.boolean(QUIET_MIRROR)

    fun mirrorPhoneAlarm(): Boolean = store.boolean(ALARM_MIRROR)

    fun followWatchAlarm(): Boolean = store.boolean(ALARM_FOLLOW)

    fun saveFollowWatchAlarm(enabled: Boolean) {
        store.edit(durable = true) { it.boolean(ALARM_FOLLOW, enabled) }
    }

    /** Mirroring was switched off and the copy of the phone alarm may still be in slot 8. */
    fun mirrorRemoving(): Boolean = store.boolean(ALARM_MIRROR_REMOVING)

    fun saveMirrorRemoving(removing: Boolean) {
        store.edit(durable = true) { it.boolean(ALARM_MIRROR_REMOVING, removing) }
    }

    fun saveMirrorPhoneAlarm(enabled: Boolean) {
        store.edit(durable = true) { it.boolean(ALARM_MIRROR, enabled) }
    }

    fun saveMirrorPhoneDnd(enabled: Boolean) {
        store.edit(durable = true) { it.boolean(QUIET_MIRROR, enabled) }
    }

    fun saveAlarms(alarms: List<WeeklyAlarm>) = store.edit(
        durable = true,
        write = ModuleConfiguration {
            it.string(ALARMS, AlarmScheduleCodec.encode(alarms))
            it.boolean(ALARM_CONFIGURED, true)
            it.boolean(ManagedSchedule.ALARMS.key, true)
            // Without slot 8 there is no copy of the phone alarm left to remove.
            if (alarms.none { alarm -> alarm.id == WeeklyAlarm.MAX_ALARMS }) it.boolean(ALARM_MIRROR_REMOVING, false)
        },
    )

    fun saveReminder(reminder: MovingReminder) = store.edit(
        durable = true,
        write = ModuleConfiguration {
            it.boolean(MOVING, reminder.enabled)
            it.boolean(MOVING_CONFIGURED, true)
            it.boolean(ManagedSchedule.REMINDER.key, true)
        },
    )

    private companion object {
        const val ALARMS = "schedule.alarms.v1"
        const val ALARM_CONFIGURED = "schedule.alarms.configured"
        const val MOVING = "schedule.moving.enabled"
        const val MOVING_CONFIGURED = "schedule.moving.configured"
        const val QUIET_ENABLED = "schedule.quiet.enabled"
        const val QUIET_START = "schedule.quiet.start"
        const val QUIET_END = "schedule.quiet.end"
        const val QUIET_CONFIGURED = "schedule.quiet.configured"
        const val QUIET_MIRROR = "schedule.quiet.mirror_phone_dnd"
        const val ALARM_MIRROR = "schedule.alarms.mirror_phone_alarm"
        const val ALARM_MIRROR_REMOVING = "schedule.alarms.mirror_removing"
        const val ALARM_FOLLOW = "schedule.alarms.follow_watch_alarm"
    }
}
