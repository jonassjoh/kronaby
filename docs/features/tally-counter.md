# Tally counter

Count with the buttons; main-dial hands show the count. Count and settings per watch, shared by all tally triggers. The start gesture only starts the mode.

## Controls

| Input | Result |
|---|---|
| Top / bottom press ×1–4 | +1…+4 / −1…−4 |
| Top / bottom long press | +10 / −10 |
| Crown press | Exit to time |
| Other crown gestures | Reset to 0 |

- Active tally receives every button event; assignments locked. No timeout.
- Range 0–3599. Minute hand `count % 60`, hour hand `count / 60`, 6° per unit (60 → hour 6°, minute 0°). 3600 would wrap.
- Vibrate on input (off by default): one pulse per start, count, reset, exit. Queue ≤ 32, dropped on disconnect; counts never dropped.

## How it works

1. Recovery marker durably saved before the first display change.
2. `remote_data` angles, then `comp_def` main dial → remote (3). Later changes send angles only; one pair, so subdials and crown complication untouched.
3. A single worker sends the latest count; intermediate positions may be skipped.
4. Exit: Managed → saved face; Only after temporary displays → Return-to face; Off or no saved face → main dial time (5). Unavailable to start when the main dial is locked.

- Main hands in use by another display (stopwatch, timer, dice, notification, reminder or automation hands): the counter does not start and reports the watch as busy; no marker is left.
- Connection lost before restore: marker stays; **Return to time** appears after reconnect and blocks new sessions until it succeeds. Never resumes counting.
- Needs `comp_def` and `remote_data`. No permissions. Prefs: `tally.value`, `tally.vibrate_on_input`, `display.restore_time`.

## Limits

- Sekel (firmware 20180515.01) display set the hour-hand scale. Untested on a watch: long idle, range-loss recovery, rapid input, vibration.
- Firmware overlays, crown complications or a watch-side remote-data timeout may affect display. A connected official app's crown ultra-long-press can interfere.

## Code

- `core/actions/TallyCounter.kt` (count, angles, control guide), `TallyCounterFeature.kt` (availability, routing, display).
- `core/dial/ModuleDisplay.kt` (`syncModuleDisplay`).
- `android/modules/tally/TallyCounterModule.kt`, `TallyPreferences.kt`; `android/ui/actions/TallyCounterModeScreen.kt`, `TallyControlGuide.kt`.
- Tests: `TallyCounterTest`, `TallyCounterFeatureTest`, `TallyDisplayTest` (shared); `TallyModuleLifecycleTest`, `TallyPreferencesTest` (Android).
