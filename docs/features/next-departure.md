# Next departure

Button module: hands show the next departure for a saved SL/Waxholmsbolaget route. Needs Watch face control set to Managed (with a saved face) or Only after temporary displays, and the main dial allowed under **Dials this app may change**.

## Settings (per watch and module copy)

Origin and destination stops; allowed modes (commuter train, metro, tram/local train, bus, ferry, on-demand, national train, accessible bus); following departures on subdials (hidden when small dials are locked; only allowed dials are used); vibrate for delays; error pulses 0–5 (default 3); duration 1–300 s (default 15).

## How it works

1. Loading: hands on the selected dials step quarter turns every 750 ms.
2. SL Journey-planner v2, up to 3 journeys. Every transit leg must use an allowed mode; walking-only dropped.
3. Time = first transit boarding; realtime if supplied, else scheduled. Past and duplicate boardings removed.
4. First → main dial (12-hour, Stockholm time); 2nd/3rd → subdials if enabled. Other dials keep saved content.
5. Countdown starts after the write, then the saved face (Managed) or the Return-to face (Only after temporary displays) is restored.

- Cancelled excluded (`isCancelled`, or `CANCELLED`/`DELETED` on journey, leg or stop); may miss some, as SL's schema doesn't list all realtime fields.
- Delay ≥ 60 s on any shown departure: one 150 ms pulse.
- No result / network error: configured pulses (150 ms on, 100 ms off, one `vibrator_start` pattern), face restored. Cancel never pulses. No retry.

## Lifecycle

- `ModuleTask` owns the display until restore. Cancel, disable, failure and disconnect restore; after process kill, next connection does.
- Loading frames finish before result/restore: interrupting one mid-write closed GATT and left hands at 00:00 on hardware.
- Partial wake lock covers result and restore; see [connection](../architecture/connection.md#temporary-displays-and-cpu-sleep).
- Diagnostics log duration, write/countdown/restore timing and how many departures were shown. No route data: line, stop and times appear on screen only.

## Network and data

- Internet only; no key or location. Sends search text and stop IDs to SL. No caching or polling. HTTP failures never disconnect Bluetooth. Credits SL via Trafiklab.
- A request ends after 30 s at the latest. Stop, disable and disconnect end it at once instead of waiting for the network.
- [Journey-planner v2](https://www.trafiklab.se/api/other-apis/sl/journey-planner-2/) `/v2/stop-finder`, `/v2/trips`; [licence](https://www.trafiklab.se/api/other-apis/sl/licence/).
- `TransitService` isolates the provider. Alternatives (ResRobot, Entur, Google Routes) need keys/billing or cover other regions.

## Limits

- Only as complete as SL's data.
- Seen on the Sekel: display, loading, restore. Unconfirmed: loading/result and screen-off fixes, pulses, mode filter, cancellations, subdials.

## Code

- `core/actions/NextDeparture.kt`, `DepartureDisplay.kt`.
- `android/modules/transit/NextDepartureModule.kt`, `SlTransitService.kt`, `StopSetting.kt`, `TransitModesSetting.kt`, `TransitSettings.kt`; `android/modules/feedback/WatchFeedback.kt`.
- Tests: `DepartureDisplayTest` (shared); `TransitSettingsTest` (Android).
