package io.github.jonassjoh.kronaby.core

import io.github.jonassjoh.kronaby.core.automation.AutomationKind
import io.github.jonassjoh.kronaby.core.automation.AutomationRequest
import io.github.jonassjoh.kronaby.core.schedules.WatchQuietHours
import io.github.jonassjoh.kronaby.core.schedules.WeeklyAlarm
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AutomationRequestTest {
    private fun parse(kind: AutomationKind, vararg extras: Pair<String, String>) =
        AutomationRequest.parse(kind) { name -> extras.toMap()[name] }

    @Test
    fun vibrateDefaultsToOnePulseAndRejectsOutOfRange() {
        assertEquals(AutomationRequest.Vibrate(1), parse(AutomationKind.VIBRATE))
        assertEquals(AutomationRequest.Vibrate(3), parse(AutomationKind.VIBRATE, "pulses" to "3"))
        assertNull(parse(AutomationKind.VIBRATE, "pulses" to "10"))
        assertNull(parse(AutomationKind.VIBRATE, "pulses" to "x"))
    }

    @Test
    fun watchDndKeepsSavedTimesUnlessGiven() {
        val request = parse(AutomationKind.WATCH_DND, "enabled" to "on", "start" to "23:30")
        assertEquals(AutomationRequest.WatchDnd(true, 23 * 60 + 30, null), request)
        val saved = WatchQuietHours(false, 22 * 60, 6 * 60)
        assertEquals(
            WatchQuietHours(true, 23 * 60 + 30, 6 * 60),
            (request as AutomationRequest.WatchDnd).applyTo(saved),
        )
        assertNull(parse(AutomationKind.WATCH_DND))
        assertNull(parse(AutomationKind.WATCH_DND, "enabled" to "true", "end" to "25:00"))
    }

    @Test
    fun showNeedsAValueAndCountsFacesAsPrefix() {
        assertNull(parse(AutomationKind.SHOW))
        val sub = parse(AutomationKind.SHOW, "value1" to "40") as AutomationRequest.Show
        assertEquals(2, sub.faces)
        assertEquals(AutomationRequest.DEFAULT_SECONDS, sub.seconds)
        assertEquals(
            3,
            (parse(AutomationKind.SHOW, "value2" to "100", "seconds" to "5") as AutomationRequest.Show).faces,
        )
        assertEquals(1, (parse(AutomationKind.SHOW, "hour" to "15") as AutomationRequest.Show).faces)
        assertNull(parse(AutomationKind.SHOW, "value1" to "101"))
        assertNull(parse(AutomationKind.SHOW, "value1" to "5", "seconds" to "61"))
    }

    @Test
    fun alarmSlotsAreSetUpdatedAndCleared() {
        val set = parse(AutomationKind.ALARM, "slot" to "2", "time" to "6:45", "days" to "mon,wed") as
            AutomationRequest.Alarm
        val alarms = set.applyTo(listOf(WeeklyAlarm(1, 420)))
        assertEquals(listOf(WeeklyAlarm(1, 420), WeeklyAlarm(2, 405, 2 or 8)), alarms)

        val off = parse(AutomationKind.ALARM, "slot" to "2", "enabled" to "false") as AutomationRequest.Alarm
        assertEquals(listOf(WeeklyAlarm(1, 420), WeeklyAlarm(2, 405, 2 or 8, false)), off.applyTo(alarms))
        assertEquals(listOf(WeeklyAlarm(1, 420)), off.applyTo(listOf(WeeklyAlarm(1, 420))))

        assertNull(parse(AutomationKind.ALARM, "slot" to "9", "time" to "6:00"))
        assertNull(parse(AutomationKind.ALARM, "slot" to "1"))
        assertNull(parse(AutomationKind.ALARM, "slot" to "1", "time" to "6:00", "days" to "funday"))
        assertEquals(WeeklyAlarm.WEEKDAYS, AutomationRequest.days("weekdays"))
        assertEquals(192, AutomationRequest.days("sat,sun"))
    }

    @Test
    fun aDayIsItsNameOrTheFirstLettersOfItAndNothingElse() {
        assertEquals(2 or 4 or 8, AutomationRequest.days("mo, Tue; WEDNESDAY"))
        assertEquals(16 or 32, AutomationRequest.days("thurs fri"))
        // These were read as Wednesday or Monday before.
        for (wrong in listOf("week", "weekday", "weekends", "weds", "mon-fri", "monday-friday", "m", "sunny")) {
            assertNull(AutomationRequest.days(wrong), wrong)
        }
        assertNull(AutomationRequest.days("mon,week"))
        assertNull(AutomationRequest.days(""))
    }
}
