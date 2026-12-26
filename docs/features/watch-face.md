# Watch face

Per-dial content, saved per watch. The official Kronaby app also writes dials and time, so each watch chooses how much this app does.

## Setup

- **Watch face control** (per watch, selector with descriptions; modes can't be read back, so this app either owns the face or stays away from it):
  - **Managed by this app**: writes the saved face and clock on save, connect, after every action, on Android time/zone/date changes, hourly and in the 30 s loop. Choosing it shows the official-app warning.
  - **Only after temporary displays** (default; also for any watch without a saved face, with every dial returning to normal time): no writes on connect, save, actions, broadcasts, hourly or in the loop, except to put back a display that was cut off (see How it works); never `timezone`, and `datetime` only on a restore (below). Temporary dial and Next departure work; when they end, the chosen **Return to** face is written once. Return-to choices are watch-owned only (Time, Date, Day of week, Step progress, as supported per dial); remote content needs continuous writes. Other saved choices fall back to Time but are kept for Managed. Native world time (needs `timezone`) is unavailable here; world time on a temporary dial needs remote hands.
    - **Set the time when returning** (default on, `dial.restore_time`): the restore also writes `datetime` for the phone zone (or the chosen zone), so the watch is correct after travel or a DST change even if the official app has not synced yet. Never in the background.
  - **Off**: no dial or clock writes; Temporary dial and Next departure unavailable. Tally still shows its count and returns the main dial to time (5).
  - Migration from the old **Control time and dials** switch (`dial.controlled`): on → Managed, off → Off; no saved face → Only after temporary displays. The new value is stored as `dial.mode`.
- **Dials this app may change** (per watch, every mode): All / Main dial only / None; a one-face watch offers All / None. `comp_def` and `remote_data` are positional, so this is a prefix length (`writableFaces` 3/2/1/0, clamped to the face count; an unknown face count counts as three). `DialWriter` truncates every mode list and hand-pair list to it and writes nothing at 0, reporting not-written. `datetime` is not a dial and follows the mode only. Stored as `dial.access`.
  - Locked main dial: Temporary dial, Next departure and the tally's start are unavailable (explained in their settings or prerequisite toast). Locked small dials are hidden in the Managed editor, the Return-to rows, Temporary dial's target list and Next departure's "following departures" switch. A recovery restore never fails because of the lock; it writes nothing there.
  - A shorter `comp_def` is assumed to leave later faces untouched, as the tally's main-only `[3]`/`[5]` already relies on; a watch that resets omitted faces would defeat the lock (see Limits).

## Content

| Content | Dials | Shown as |
|---|---|---|
| Time | Any | Phone zone (default) or chosen IANA zone |
| World time | Any | Zone per dial; with home time set, shows home zone while away. Native dials share one offset; several independent zones use remote hands |
| Date | Main, 0–31 subdial | Mode 0; main dial day 15 → minute 15 |
| Day of week | Weekday subdial | Mode 28 |
| Date and weekday | Main (remote hands) | Drawn by the phone: minute hand on the day's minute mark (day 15 → minute 15), hour hand on the weekday's hour number, 1 = first day of the week in the phone's locale (`WeekFields` of the system locale, not of a language chosen for this app). The date is the one the watch clock shows: the chosen zone where this app sets the clock with it (Managed, or Restore only with the time set on restore), otherwise the phone's. Managed: rewritten with every sync, so it changes at most 30 s after midnight, only while connected. Restore only: written once per temporary display, so one that crosses midnight keeps the old date. **Not yet verified on hardware.** |
| Step progress | Main, 0–100 subdial | Mode 4, vs. watch step goal ([Activity](activity.md)) |
| Temperature | Remote | Air/apparent, °C/°F; 6°/unit or printed 0–100 at 3°/unit; negatives anticlockwise |
| Chance of rain | Remote | Max hourly probability (incl. snow), next hour or rest of day; 2%/minute mark |
| Sunrise/sunset | Remote | City-local time of next event: clock hands, or one turn per day on a dial that only offers 0–24 |
| UV index | Main; 0–12/24/60/31 subdial | Current hour (default) or today's max |
| Phone battery | Main, 0–100 subdial | 0% → 0°, 100% → 300° |
| Day progress | Main, 0–100 subdial | Part of the phone-local day that has passed; 0% → 0°, 100% → 300° |
| Year progress | Main, 0–100 subdial | Part of the year that has passed, same scale |
| Moon phase | Main, 0–100 subdial | Position in the moon's cycle, same scale: 0 new, 25 first quarter, 50 full, 75 last quarter. Mean synodic month from the new moon of 2000-01-06 18:14 UTC, up to about half a day off the real moon. No network |
| Humidity | Main, 0–100 subdial | Relative humidity of the current hour, same scale |
| Wind | Main, 0–100 subdial | Wind speed at 10 m in km/h, same scale, capped at 100 |
| Air quality | Main, 0–100 subdial | European air quality index of the current hour, same scale, capped at 100 |
| Next alarm | Any | Time of the phone's next alarm (`AlarmManager.getNextAlarmClock`) if within 24 h: clock hands, or one turn per day on a 24-hour dial. None → normal time |
| Next calendar event | Any | Start of the next event within 24 h that is not all-day, declined or in a hidden calendar (`CalendarContract.Instances`, start times only, `READ_CALENDAR`, asked at most once a minute); shown like the next alarm |

- Watch-owned modes run from the watch clock and work disconnected. Date/weekday follow the base clock.
- Remote content needs `remote_data` and `cap` field 4; refreshed every 30 s. Missing, invalid or > 1 h old → normal time, never zero. Before the first remote values of a connection `DialWriter` writes `remote_data_config` (`[120, 0, 0]` per written slot, the official app's values, see `protocol.md`) where the watch has the command. Without it an Apex (firmware 20180911.01.03) showed the temperature on its right subdial for seconds and then 0, while the watch still reported the value and the mode (read form `[id, []]`); with it the hand stayed (2026-12-21).
- UV: hourly = Open-Meteo mean over the preceding hour, shifted to interval start; daily = `uv_index_max` (includes a passed peak). Angle truncated: /12 on 0–12 (cap 11), /24 on 0–24 (cap 23), /30 on 0–31 (cap 29); 0–60 treated as 0–12. Caps prevent wrap-around. Older capability layout: subdials use 0–12.
- Battery: current battery broadcast read once per sync, only if needed. Invalid → unknown. No permission.

## Temporary dial

Button module: dial, content, duration (1–300 s, default 10). Needs Managed with a saved face, or Only after temporary displays, and the target dial allowed. Countdown starts after the write; repeat presses don't extend. Owns the display. Timeout, disable, cancel and disconnect restore; after process death, restored on next connection.

## How it works

- `comp_def` modes: time 5, world 1, date 0, steps 4, weekday 28, remote 3 (main) / 10 (subdial 1) / 36 (subdial 2). Unchanged native modes not rewritten.
- `remote_data`: angle pairs up to the last visible remote dial, preserving slot 4 (crown double-press complication).
- `datetime`: local time, plus UTC offset if `cap` field 37. `timezone`: native world-time offset.
- Managed only: the 30 s loop also catches DST; DST changes while disconnected apply on reconnect.
- A restore writes cached data only (no weather, calendar or Home Assistant request), so hands shown for a few seconds are not held by a slow network; the next 30 s sync fetches what is due.
- Cut-off displays: before the first write of a temporary face or of main hands (notification, reminder, automation, stopwatch, timer, dice, profile switch) `dial.shown.pending` is saved durably; a completed restore clears it. While it is set and nothing owns the display (connection lost, app closed or killed), the next background sync, at the latest the one after connecting, makes the restore's own write once: the saved face (Managed), the Return-to face with the time if set (Only after temporary displays), or main dial time (Off, no saved face). The tally keeps its own marker and **Return to time**.
- An app-side disconnect (Disconnect, app closed without a background connection) first puts back hands still shown for a notification, a reminder or an automation.
- A saved face the connected watch cannot show (saved while disconnected, or two native world-time zones once the phone leaves the home zone) is not written and the page says so. The clock is still set where the mode sets it, and a restore returns the main dial to time instead of failing.
- Only legacy `complications` command → clock sync only (Managed). Unknown layouts (`cap` missing or unreadable, no known model) → no face writes; main hands (tally, notification and reminder hands, timer, stopwatch, dice) still work with `comp_def` and `remote_data`.
- `DialController`: zones, forecasts, serialized writes, per-watch reconciliation; asks `syncPlan(trigger)` (`WatchFaceMode.kt`) before every write. `DialWriter`: encoding and the dial lock; the only code that sends `comp_def` or `remote_data` (`DialWriteBoundaryTest` fails otherwise). Each content is a `DialFeature`.

## Weather data

- Humidity and wind come with the forecast request; air quality from the separate [Open-Meteo air quality API](https://open-meteo.com/en/docs/air-quality-api) (`european_aqi`), asked only while an air quality dial is shown. If that request fails, only the air quality content shows no data.
- [Open-Meteo](https://open-meteo.com/en/docs) forecast and [geocoding](https://open-meteo.com/en/docs/geocoding-api); credits Open-Meteo (CC BY 4.0) and GeoNames. Public endpoint is non-commercial.
- Sends search text and city coordinates; phone location never used. City saved; forecasts in memory, reused 1 h (also across reconnections of a watch with the same city), failures retried ≥ 5 min apart. Not logged; failures never disconnect Bluetooth.

## Limits

Remote hands and return to time seen on the Sekel (via tally, Next departure). Content types, subdial scales, world/home time and DST unchecked. Unverified: the three modes alongside the official app, and that a shorter `comp_def` leaves later faces untouched for 2- and 3-face lists on each model (the lock depends on it); see [hardware testing](../hardware-testing.md).

## Code

- `core/dial/`: `DialConfiguration.kt` (incl. `DialAccess`), `WatchFaceMode.kt`, `DialCapabilities.kt`, `DialWriter.kt`, `DateDialSupport.kt`, `DayOfWeekDialSupport.kt`, `StepsDialSupport.kt`, `PercentageDialSupport.kt`, `UvDialScale.kt`, `WeatherSnapshot.kt`.
- `core/actions/TemporaryDialFeature.kt`, `TemporaryDialDisplay.kt`.
- `android/dial/`: `DialController.kt`, `DialClock.kt`, `DialPreferences.kt`, `DialPresentation.kt`, `NextCalendarEvent.kt`, `OpenMeteoWeather.kt`, `PhoneBatterySource.kt`.
- `android/modules/dial/TemporaryDialModule.kt`, `android/ui/dial/WatchFaceEditor.kt`, `WatchFaceControls.kt`, `DialSettingsEditor.kt`; `ui/designsystem/OfficialAppSwitch.kt` (`OfficialAppConfirmation`).
- Tests: `DialFeatureTest`, `DialSessionTest`, `DialWriterTest`, `DateDialTest`, `DayOfWeekDialTest`, `StepsDialTest`, `UvDialTest`, `PhoneBatteryDialTest`, `TemporaryDialFeatureTest`, `WatchFaceModeTest` (shared); `DialClockTest`, `DialPreferencesTest`, `DialWriteBoundaryTest`, `TemporaryDisplayPowerTest`, `WatchFaceEditorTest` (Android).
