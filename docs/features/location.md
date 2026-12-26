# Location

Uses of the phone's location:

- **Remember this place**: button module; one saved place per module copy, with Open in maps and Clear. "Also save with the app closed" requests background location (Android 10+).
- **Location after connection loss**: per-watch setting; records the phone's position 10 s after a ready watch drops unexpectedly.
- **Watch profiles**: switching by place uses the last known position. Switching it on without a known position asks for the location permission; when the dialog closes, the position is stored if there is one now, otherwise a toast says that there is none.

## How it works

- Each capture is one request via AndroidX `LocationManagerCompat` (network, or GPS with fine permission); no Play Services. 15 s timeout.
- Valid fix: reported accuracy, valid coordinates, age ≤ 2 min. Otherwise previous place kept.
- Remember this place only uses the phone: a watch busy with a notification, a dial sync or a step read holds up neither the press nor the save. It ends with the connection.
- Results bound to the requesting copy/watch; disconnect, disable, remove, switch or clear cancels. Results after the app is hidden are discarded, unless location is allowed all the time.
- Connection loss: a watch that is ready again during the wait cancels; a failed reconnection attempt does not. Manual disconnect, app close and any other disconnect the app makes itself (also with location allowed all the time), failed first connection, switching or forgetting never record. No retries. Disabling keeps the stored place.
- Durable save before UI update.

## Permissions and data

- `ACCESS_COARSE_LOCATION` or `ACCESS_FINE_LOCATION`. Optional `ACCESS_BACKGROUND_LOCATION`: Remember this place, lost-watch, place profiles and the emergency SMS position also work while the app is closed. Granting doesn't enable the setting. No upload.
- Per-watch private prefs (lost-watch: `lost-watch.place.v1`). Never logged; leaves the app only via Open in maps.

## Limits

Unverified on hardware: providers, permission flows, range loss.

## Code

- `core/actions/SavedPlace.kt`.
- `android/modules/location/LocationBookmarkModule.kt`, `BookmarkCapture.kt`, `AndroidBookmarkLocation.kt`.
- `android/location/LostWatchController.kt`, `android/ui/settings/LostWatchScreen.kt`.
- Tests: `QuietPlaceHabitTest` (shared); `BookmarkCaptureTest`, `LostWatchControllerTest` (Android).
