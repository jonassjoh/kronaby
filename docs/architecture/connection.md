# Connection lifecycle

## Connecting

- Device list: bonded, Android-connected and scanned devices. Bonded needs no advertising or location permission. Scan hints only sort; a device without the Kronaby service fails.
- States: `CONNECTING` (GATT + Device Information) → `DISCOVERING_COMMANDS` (or cache) → `READING_IDENTIFICATION` → capabilities → `READY`. Features run only in `READY`.
- Init failures close the connection; no silent retry. Disconnect cancels jobs and clears identity, capabilities, battery.
- `WatchRuntime` owns GATT; the session serializes ops. Intentional disconnect waits for module cleanup (e.g. tally back to time).
- Never removes a bond or resets the watch.

## Saved watches

- Settings lists saved watches at the top ("Add watch" when there are none). Each opens a watch page: status, model, firmware, battery, connect/disconnect, rename, forget.
- Every watch whose connection setup finished is listed (`READY` and the writes that follow it); a setup cancelled before that saves nothing.
- Names: optional, trimmed, ≤ 60 chars, no control chars. Bluetooth name is the default; user edits never overwritten.
- Addresses never in diagnostics.
- Switching requires disconnected + idle; loads that watch's data with auto-reconnect paused; no connect or writes.
- Forget is local only: per-watch data, bond, association and watch settings stay; same address restores them. Forgetting the selected watch leaves none selected.
- Forget disconnects only the watch it forgets. While another watch of the slot holds the link, it toasts which one to disconnect first; a forget the runtime refuses is toasted too.
- One connected watch. Stale callbacks rejected by session ownership; presence filtered by address. Address change: reselect manually.
- One durable commit per change, memory updated after. Old single-target data migrates on read.

## Reconnect policy

| Situation | Behaviour |
|---|---|
| App to foreground | One attempt per visit, no loop |
| User Disconnect | Auto-reconnect paused and persisted; survives reopen, reboot, BT toggle, presence |
| Reconnect saved watch / manual connect | Pause cleared |
| Bluetooth off | Cleanup, no pause; one foreground attempt when back |
| Lost in background | Bounded attempts (below) |

Reconnect replays nothing (tally stays off, with Return to time if cleanup failed). The saved face is reapplied in Managed mode only; unknown alarms and step goals are never overwritten.

## Background operation

- Settings → Keep connected in the background: on by default unless the user chose otherwise earlier. One setting for all watch slots; a change applies to every slot at once.
- Needs one-time companion consent per watch: Android's dialog opens on that watch's first connect; Settings row as fallback.
- Only `onStop` counts as leaving the app; system dialogs (permissions, companion consent) don't drop the connection.
- Background requires Android 12+ (API 31), a saved watch, Bluetooth permission and a companion-device association. Android 8–11: foreground only.
- `CompanionDeviceService` presence binding only: no foreground service, alarms, WorkManager or scan.
- A presence event goes to the watch slot whose saved (reconnect) watch it names, also while another watch is selected there after a failed connection.
- A live connection is kept on focus loss even before presence is reported (watches stop advertising while connected).
- `BOOT_COMPLETED` / `MY_PACKAGE_REPLACED` receiver restores presence observation within 8 s; doesn't connect.
- Best effort: not after force-stop or before first unlock; vendor battery limits apply; needs Android to bind the service.

### Bounded background reconnects

`BackgroundReconnectController` is the only scheduler. Requires: unpaused saved target, opt-in, permission, confirmed presence registration, Bluetooth on, device present, UI in background, idle.

- First attempt immediate, then 5, 15, 30, 60, 120 s after the previous attempt ends. Max 6 per presence episode.
- Budget refills only after 2 min continuously `READY`.
- Duplicate presence callbacks are ignored. Foreground cancels pending work.
- Exhausted: wait for new presence or manual reconnect.

### Temporary displays and CPU sleep

- Screen off, Android suspends timers (an 8 s Next departure result stayed ~30 s).
- Temporary dial, Next departure and the results of Stopwatch, Timer, Dice and Switch pusher profile hold a partial wake lock from result write to restore. Timeout = duration + 120 s; released on restore, disconnect or switch; owner-only.
- Not for loading frames, faces or tally.

## Code and tests

- `android/app/WatchRuntime.kt`; `android/bluetooth/`: `AndroidWatchTransport.kt`, `DeviceListing.kt`, `CompanionWatchManager.kt`, `WatchCompanionService.kt`, `CompanionBackgroundPolicy.kt`, `BackgroundReconnectController.kt`, `BackgroundRestoreReceiver.kt`, `ForegroundReconnectPolicy.kt`, `BackgroundPreferences.kt`.
- `android/persistence/RememberedWatchStore.kt`, `android/ui/settings/WatchDetailScreen.kt`, `android/dial/TemporaryDisplayPower.kt`.
- Tests: `BackgroundReconnectControllerTest`, `CompanionBackgroundPolicyTest`, `ForegroundReconnectPolicyTest`, `BackgroundPreferencesTest`, `DeviceListingTest`, `RememberedWatchTest`, `SavedWatchesTest`, `ForgetStepTest`, `TemporaryDisplayPowerTest`.

## Sharing the link with other apps

- The official app usually stays connected; all apps share one BLE link and one command characteristic.
- Long responses (command-map pages) need several partial reads at the default MTU. Another client can change the value in between; Android then fails the read with status 7.
- Transport requests MTU 517 (the Sekel stays at 23). Read-only queries (command map, build info, `cap`) retry up to 3 times on a GATT error status; writes never.
- A GATT error status doesn't close the link (`GattStatusException`); timeouts, rejected operations and a write cancelled half way do.
- A command that ends with the link closed ends the session (`DISCONNECTED`), also when its caller ignores the error. Only a loss reported by Bluetooth counts as a link loss.
- Android binds `WatchCompanionService` only on a presence event (BT connected or BLE appeared). Until then the process is an ordinary cached app: Motorola's freezer can freeze it and Android ignores its wake locks, so temporary displays overrun and button events wait.
- Approving the association while the official app holds the link produces no event. So while connected and unbound, the app stops and restarts presence observation (at most once a minute; on approval, connect and foreground); Android then reports "Device is already present" and binds.
- Still unbound: Settings says background starts on the next reconnect and links to Bluetooth settings.
- Once bound, the package is exempted and runs at perceptible priority (verified on a Moto Edge 70, Android 16).
