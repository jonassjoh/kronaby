# Phone controls

Button modules acting on the phone only.

## Find my phone

- Chosen sound (default: current alarm sound) on the alarm stream, ≤ 30 s. Same gesture, Stop, disable or disconnect stops it. Loops on Android 9+ only.
- Optional Maximum alarm volume: raised while ringing, restored unless changed meanwhile.
- DND untouched; toast if volume can't be set or DND blocks alarms. May still be inaudible (DND, fixed-volume devices, vendor policy, missing URI).

## Mute / unmute phone

- Normal → Silent; Silent/Vibrate → Normal, reading the current mode each press. `AudioManager.setRingerMode` via `PhoneRinger`.
- Needs notification-policy access (ringer changes can alter DND), checked before each change. Refusal reported once; no retry or disconnect.

## Quiet ringing calls

- If the watch is ready and the phone ringing, the notification listener requests `HINT_HOST_DISABLE_CALL_EFFECTS`. A press while the watch vibrates for the call still counts. Reported as *requested*: Android or the dialer may ignore it. Doesn't answer, reject or change volume/DND.
- Lease ≤ 90 s, not extended by repeat presses. Released on ringing end, lost phone-state/listener access (polled every 250 ms), disable, remove, rebind or disconnect.
- Only this app's hint is touched; one lease token per module copy. Never persisted. If clearing fails, the app points to Restore call sounds or revoking notification access.
- `TelecomManager.silenceRinger` not used: needs privileged permission or dialer role.

## Permissions

| Module | Permissions |
|---|---|
| Find my phone | None (uses `MODIFY_AUDIO_SETTINGS`) |
| Mute / unmute phone | Notification-policy access |
| Quiet ringing calls | Notification access, `READ_PHONE_STATE` |

Only the sound URI is stored besides assignments. No contacts or call logs read; the ringing caller's number only for the Decline call SMS reply.

## Limits

Unverified on hardware; depends on phone, dialer and Android version.

## Code

- `core/actions/MutePhoneFeature.kt`, `PhoneActions.kt`, `CallSoundRequests.kt`.
- `android/modules/phone/FindPhoneModule.kt`, `AlarmVolumeOverride.kt`, `MutePhoneModule.kt`, `QuietCallModule.kt`, `CallSilenceController.kt`; `android/notifications/CallSoundAccess.kt`.
- Tests: `MutePhoneFeatureTest`, `CallSoundRequestsTest`, `AdditionalActionsTest` (shared); `AlarmVolumeOverrideTest`, `CallSilenceControllerTest` (Android).
