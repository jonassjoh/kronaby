# Activity

Watch step count, daily goal, local history and Health Connect export. Dial display: [Watch face](watch-face.md#content).

## How it works

- `steps_day` = `[id, daysAgo]`. Reply: 2 or 4 ints; first = steps, last = day of month; middle fields unused.
- Accepted only if day of month matches and phone date/zone didn't change mid-request. No month/year in reply, so a wrong watch calendar isn't fully detectable.
- History: one value per date per watch, 31 dates. Newer reading replaces, even if lower (values are partial totals).
- **Manage step goal and activity** (default off, per watch; enabling asks for confirmation, as the official app may manage it too). Off: goal never written, no automatic collection, page hidden, choices kept.
- Auto collection (on by default, per watch): 5 s after ready, then 30 min after each attempt; 1 min retry if busy. No service or wake lock; stops on disconnect, switch, disable or unmanage. Bad replies skipped.
- Manual: read today, or import 7 days (offsets 0–7; all 8 valid or nothing saved). Replaces those dates.
- Goal: `steps_target` = int, 500–30,000 step 500; editor suggests 10,000. Stepped or typed; a typed number is taken over on Save, one that is no valid goal is refused with a toast and nothing is sent. Sent with the page Save once stepped or typed; stored after write and prefs commit. Never sent on reconnect.

## Health Connect

- Android 14+ only, platform API (no Jetpack). Permission `android.permission.health.WRITE_STEPS`.
- Exports the selected watch's latest current-day reading as one record: local midnight → read time, in the zone it was read.
- Client ID = SHA-256(watch identity + date), version = read time, so re-export replaces.
- Refused: past dates, readings without stored zone, changed zone, future timestamps, empty intervals. Zero allowed.
- Multiple watches may overlap; Health Connect merges.
- `HealthPrivacyActivity` serves the privacy link without starting the watch runtime.
- Exports survive clearing the app or forgetting the watch.

## Data

Per-watch private prefs; excluded from diagnostics (`steps_target` payloads and step replies not logged; a `steps_now` event only with name and size, once the command map is known). Reading needs no health permission.

## Limits

Unverified on hardware: accuracy, 4-int reply, goal on watch, Health Connect entries.

## Code

- `core/activity/WatchSteps.kt` (`StepsProtocol`, `StepGoal`), `core/connection/WatchQueryClient.kt`.
- `android/activity/ActivityController.kt`, `ActivityPreferences.kt`; `android/ui/activity/ActivityEditor.kt`, `HealthStepsScreen.kt`.
- `android/health/HealthStepsExport.kt`, `AndroidHealthSteps.kt`; `android/HealthPrivacyActivity.kt`.
- Tests: `WatchStepsTest`, `StepsDialTest` (shared); `ActivityControllerTest`, `ActivityEditorTest`, `HealthStepsExportTest` (Android).
