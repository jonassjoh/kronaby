# Architecture overview

`android/shared/` (`core/…`): protocol, connection, feature logic; no Android APIs. `android/androidApp/` (`android/…`): Bluetooth, permissions, persistence, platform effects, Compose UI. Rules: [AGENTS.md](../../AGENTS.md). New button module: [`add-watch-module` skill](../../.agents/skills/add-watch-module/SKILL.md).

| Part | Code | Role |
|---|---|---|
| Transport | `android/bluetooth/AndroidWatchTransport.kt` | One GATT connection, one op at a time, timeouts |
| Session | `core/connection/WatchSession.kt` | Discovery, identification, capabilities, serialized queue, events |
| Runtime | `android/app/WatchRuntime.kt` | Owns Bluetooth, session, watch, module binding; app-scoped |
| Modules | `android/modules/…` | One folder per button module, listed in `ModuleCatalogue.kt` |
| Dial controller | `android/dial/DialController.kt` | Sole writer of face and hand packets, via `DialWriter` |
| Companion controllers | `android/schedules/`, `activity/`, `notifications/`, `calibration/`, `location/` | Non-button features |
| UI | `android/ui/…` | Compose; shared components in `ui/designsystem/` |

## Modules

- `ModuleCatalogue.kt` is the only production list. Each entry is a factory (Android deps + injected identity) used for originals and copies. `WatchRuntime`, `FeatureRegistry`, `WatchActionStore` and common screens never reference a concrete module.
- Interface: `android/modules/WatchModule.kt`. No shared state bag, no casting.

### Identities and copies

- `WatchAction` (`core/actions/ActionAssignment.kt`) is persisted. Never rename originals (e.g. `TALLY_COUNTER`).
- Copies: `#2`, `#3`…, lowest free number. Own namespace `copy.<identity>.`, scope and display ownership. Removal deletes all in one edit.
- Retired `CAMERA` kept only for parsing. `WatchActionStore.removeUnavailableModules` drops data for uninstalled identities on load.

## Dispatch

Shared features depend on `WatchCommandClient` and small platform interfaces. `CommandWatchFeature` does availability and exact matching.

`FeatureRegistry`, per button event:

1. Active-mode owner gets it first. Ownership is captured before dispatch, so a consumed exit gesture isn't replayed to another module.
2. Otherwise, enabled modules with an exact assignment match.

- Modules never check Enabled. `WatchRuntime.executeModule` applies the same readiness/disconnect/active-mode checks for app-started actions.
- Cleanup runs even for disabled modules; saving Enabled off calls `deactivate`.
- New session = new feature instances. Queued work is tied to its session and rejected after it ends.
- Bluetooth display/feedback failure disconnects. Phone-side failure (media, audio, HTTP) is reported, not retried.

## Display ownership

- `core/dial/DialWriter.kt` encodes and enforces the per-watch dial lock (writable prefix); it is the only sender of `comp_def`/`remote_data` (`DialWriteBoundaryTest`). `DialController` owns the one writer and serializes all display writes; the watch-face mode (`WatchFaceMode.kt`, `syncPlan`) decides when it may write.
- Modules never hold their own writer: tally uses `WatchHandDisplay` (`mainDialWritable`, `showMainHands`, `restore`); Temporary dial and Next departure use `DialController`. Each reports itself unavailable when its dial is locked.
- `core/dial/DisplayOwnership.kt`: only the current owner may change or restore. Restore checks ownership before clearing overrides and releases only after writes succeed; a display that was refused, or a restore that cannot run at its moment, gives the claim back at once. Cleanup and restores use cached weather.
- `ModuleTask`: cancellable temporary mode; restoration is non-cancellable; no new job until cleanup finishes.
- `syncModuleDisplay`: writes a recovery marker before the first display write, restores the full face before clearing it (tally).
- `DialController` keeps its own marker (`dial.shown.pending`) for every other temporary face and main-hand display; while it is set and nothing owns the display, a background sync makes the restore ([watch face](../features/watch-face.md#how-it-works)).
- `DialController.keepTemporaryDisplayAwake`: bounded wake lock, see [connection](connection.md#temporary-displays-and-cpu-sleep).
- Temporary features have a saved duration (1–300 s, NumberStepper) per watch and copy, counted from the result write. Tally exits manually.
- `DialFeature` (`core/dial/`): settings → angles or modes. Previews: `android/dial/DialPresentation.kt`.

## Persistence

- Per-watch app-private SharedPreferences, namespace = SHA-256 of the device key. Backup disabled.
- `WatchActionStore.saveModuleConfiguration`: bindings, Enabled and `ModuleConfiguration` in one edit.
- Modules own typed codecs via `ModulePreferenceWriter`; the store has no feature keys. Keep existing keys (e.g. `tally.value`).
- Recovery markers use a durable commit before display writes.
- Store identity and config, never connection state. Empty local store never clears watch settings.

## Drafts

- `android/ui/actions/ModuleDraft.kt`: pusher, gesture, Enabled; modules add a typed `ModuleEditor`. Survives recreation.
- Saving enabled requires valid settings; disabling an unchanged draft always allowed.

## Code and tests

- `core/actions/`: `FeatureRegistry.kt`, `WatchFeature.kt`, `ModuleEnablement.kt`, `ModuleTask.kt`, `PhoneActions.kt`.
- `core/dial/`: `DialWriter.kt`, `DisplayOwnership.kt`, `ModuleDisplay.kt`.
- `android/modules/`: `ModuleCatalogue.kt`, `WatchModule.kt`. `android/persistence/`: `WatchActionStore.kt`, `ModulePreferences.kt`, `AssignmentCodec.kt`.
- Shared tests: `FeatureRegistryTest`, `ModuleDispatchTest`, `ModuleEnablementTest`, `ModuleInstancesTest`, `ModuleDisplayTest`. Android: `ModuleCopiesTest`, `ModuleTransactionTest`, `AssignmentCodecTest`, `ModuleDraftTest`, `ModuleEditorTest`.
