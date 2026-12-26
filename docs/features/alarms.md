# Alarms and Get moving

Weekly alarms and the inactivity reminder, stored on the watch.

## Alarms

- Up to 8: time, weekdays (≥ 1), enabled. Weekly only; watch clock.
- Save replaces the watch's list with enabled alarms: `alarm` = `[hour, minute, weekdayMask, …]`, bits 1 (Mon)–7 (Sun). None enabled → empty list.
- Can't be read back. Never sent on open or connect, so an empty local list never clears the watch. "Send again" resends.
- Stored locally after write and prefs commit; otherwise draft kept. No retry; process death mid-write can desync.

## Get moving

- On: `stillness` = `[60, 10, 8, 19]` (timeout, window, start hour, end hour). Off: `[0, 0, 0, 0]`. Other values withheld until confirmed on hardware.
- Sent only on Save/resend; per watch. Watch-side only; phone quiet hours don't apply.

## Shared rules

- Each page (and Watch quiet hours) starts with a **Manage … in this app** switch (default off, per watch; enabling warns that the official app may manage the same setting). Off is local only: page hidden, setting never written, draft kept. Turning it back on sends the setting on Save. Alarms off also ends the copy of the phone's next alarm (see Watch schedules in `more-features.md`).
- Untouched pages show no Save bar; "Send to watch" (or "Send … again") writes the current values.
- Need the discovered command; hidden on display watches (`show_view`).
- Writes need a ready watch and no other operation running; disconnect cancels; stale completions ignored.
- Never write `alert_assign`, `dnd`, clock, onboarding or reset. No permissions.

## Limits

Writes unacknowledged. Unverified on hardware: firing, snooze/dismiss, empty list, reminder timing.

## Code

- `core/schedules/WatchSchedules.kt` (`WeeklyAlarm`, `MovingReminder`, `AlarmScheduleCodec`), `core/protocol/WatchProtocol.kt`.
- `android/schedules/ScheduleController.kt`, `SchedulePreferences.kt`; `android/ui/schedules/ScheduleEditor.kt`.
- Tests: `WatchSchedulesTest` (shared); `ScheduleControllerTest` (Android).
