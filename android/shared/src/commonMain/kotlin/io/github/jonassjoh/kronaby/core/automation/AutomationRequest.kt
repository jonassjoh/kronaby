package io.github.jonassjoh.kronaby.core.automation

import io.github.jonassjoh.kronaby.core.schedules.WatchQuietHours
import io.github.jonassjoh.kronaby.core.schedules.WeeklyAlarm

enum class AutomationKind { VIBRATE, WATCH_DND, SHOW, ALARM }

/** Extra names shared by every automation command; values arrive as text (Tasker sends strings). */
object AutomationExtras {
    const val PULSES = "pulses"
    const val ENABLED = "enabled"
    const val START = "start"
    const val END = "end"
    const val HOUR = "hour"
    const val MINUTE = "minute"
    const val VALUE1 = "value1"
    const val VALUE2 = "value2"
    const val SECONDS = "seconds"
    const val SLOT = "slot"
    const val TIME = "time"
    const val DAYS = "days"
}

/** A validated request from another app. Parsing is strict: anything out of range rejects the whole request. */
sealed interface AutomationRequest {
    val kind: AutomationKind

    /** 1–9 short pulses. */
    data class Vibrate(val pulses: Int) : AutomationRequest {
        override val kind get() = AutomationKind.VIBRATE
    }

    /** Watch quiet hours; times default to the saved ones when omitted. */
    data class WatchDnd(val enabled: Boolean, val startMinute: Int?, val endMinute: Int?) : AutomationRequest {
        override val kind get() = AutomationKind.WATCH_DND

        fun applyTo(saved: WatchQuietHours): WatchQuietHours =
            WatchQuietHours(enabled, startMinute ?: saved.startMinute, endMinute ?: saved.endMinute)
    }

    /**
     * Temporary hand positions. [mainHour]/[mainMinute] are minute marks 0–59 (0 = 12 o'clock) for the main dial,
     * [value1]/[value2] are 0–100 % of a full turn on subdial 1/2.
     */
    data class Show(val mainHour: Int?, val mainMinute: Int?, val value1: Int?, val value2: Int?, val seconds: Int) :
        AutomationRequest {
        override val kind get() = AutomationKind.SHOW

        /** Number of faces the request writes, as a prefix from the main dial. */
        val faces: Int get() = when {
            value2 != null -> 3
            value1 != null -> 2
            else -> 1
        }
    }

    /** Sets or clears one of the eight alarm slots. */
    data class Alarm(val slot: Int, val minuteOfDay: Int?, val weekdayMask: Int?, val enabled: Boolean) :
        AutomationRequest {
        override val kind get() = AutomationKind.ALARM

        fun applyTo(alarms: List<WeeklyAlarm>): List<WeeklyAlarm> {
            val existing = alarms.firstOrNull { it.id == slot }
            val others = alarms.filterNot { it.id == slot }
            val minute = minuteOfDay ?: existing?.minuteOfDay ?: return others
            val days = weekdayMask ?: existing?.weekdayMask ?: WeeklyAlarm.EVERY_DAY
            return (others + WeeklyAlarm(slot, minute, days, enabled)).sortedBy { it.id }
        }
    }

    companion object {
        const val MAX_PULSES = 9
        const val DEFAULT_SECONDS = 10
        const val MAX_SECONDS = 60

        fun parse(kind: AutomationKind, extra: (String) -> String?): AutomationRequest? = try {
            when (kind) {
                AutomationKind.VIBRATE -> Vibrate(
                    extra(AutomationExtras.PULSES)?.let { int(it, 1..MAX_PULSES) ?: return null } ?: 1,
                )

                AutomationKind.WATCH_DND -> {
                    val start = extra(AutomationExtras.START)?.let { time(it) ?: return null }
                    val end = extra(AutomationExtras.END)?.let { time(it) ?: return null }
                    WatchDnd(bool(extra(AutomationExtras.ENABLED)) ?: return null, start, end)
                }

                AutomationKind.SHOW -> {
                    val hour = extra(AutomationExtras.HOUR)?.let { int(it, 0..59) ?: return null }
                    val minute = extra(AutomationExtras.MINUTE)?.let { int(it, 0..59) ?: return null }
                    val value1 = extra(AutomationExtras.VALUE1)?.let { int(it, 0..100) ?: return null }
                    val value2 = extra(AutomationExtras.VALUE2)?.let { int(it, 0..100) ?: return null }
                    val seconds = extra(AutomationExtras.SECONDS)?.let { int(it, 1..MAX_SECONDS) ?: return null }
                    if (listOf(hour, minute, value1, value2).all { it == null }) return null
                    Show(hour, minute, value1, value2, seconds ?: DEFAULT_SECONDS)
                }

                AutomationKind.ALARM -> {
                    val slot = int(extra(AutomationExtras.SLOT), 1..WeeklyAlarm.MAX_ALARMS) ?: return null
                    val enabled = extra(AutomationExtras.ENABLED)?.let { bool(it) ?: return null } ?: true
                    val minute = extra(AutomationExtras.TIME)?.let { time(it) ?: return null }
                    if (enabled && minute == null) return null
                    val days = extra(AutomationExtras.DAYS)?.let { days(it) ?: return null }
                    Alarm(slot, minute, days, enabled)
                }
            }
        } catch (_: IllegalArgumentException) {
            null
        }

        private fun int(text: String?, range: IntRange): Int? = text?.trim()?.toIntOrNull()?.takeIf { it in range }

        private fun bool(text: String?): Boolean? = when (text?.trim()?.lowercase()) {
            "true", "1", "on", "yes" -> true
            "false", "0", "off", "no" -> false
            else -> null
        }

        /** "HH:MM" in 24-hour time → minute of day. */
        fun time(text: String): Int? {
            val parts = text.trim().split(':')
            if (parts.size != 2) return null
            val hour = int(parts[0], 0..23) ?: return null
            val minute = int(parts[1], 0..59) ?: return null
            return hour * 60 + minute
        }

        /**
         * "daily", "weekdays", "weekend" or a comma list of mon…sun → ISO weekday bits 1–7. A day is its English name
         * or the first letters of it, at least two; anything else is refused, as "week" or "mon-fri" would otherwise
         * set an alarm for the wrong days.
         */
        fun days(text: String): Int? {
            val value = text.trim().lowercase()
            when (value) {
                "daily", "every day", "all" -> return WeeklyAlarm.EVERY_DAY
                "weekdays" -> return WeeklyAlarm.WEEKDAYS
                "weekend" -> return WEEKEND
            }
            var mask = 0
            for (part in value.split(',', ' ', ';').filter { it.isNotBlank() }) {
                val index = DAY_NAMES.indexOfFirst { part.length >= SHORTEST_DAY_NAME && it.startsWith(part) }
                if (index < 0) return null
                mask = mask or (1 shl (index + 1))
            }
            return mask.takeIf { it != 0 }
        }

        private const val WEEKEND = 192
        private const val SHORTEST_DAY_NAME = 2
        private val DAY_NAMES = listOf("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday")
    }
}
