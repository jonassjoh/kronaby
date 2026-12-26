# Watch protocol

Observed behaviour only. Prior work: [joakar/kronaby](https://github.com/joakar/kronaby), [victorcrimea/kronaby](https://github.com/victorcrimea/kronaby).

## GATT

| Item | UUID |
|---|---|
| Service | `6e406d41-b5a3-f393-e0a9-e6414d494e41` |
| Command (write, then read reply) | `6e401980-b5a3-f393-e0a9-e6414d494e41` |
| Event (notify) | `6e401981-b5a3-f393-e0a9-e6414d494e41` |

Device Information model (`2a24`) and firmware (`2a26`) are read if present; serial number never. Proprietary traffic is [MessagePack](architecture/messagepack.md), one value per write/read/notification, no framing.

## Command map

IDs differ per firmware (Sekel update: `button` 6 → 8, `vibrator_start` 72 → 81). Never hard-code; resolve by name.

- Write `[0, page]` for page 0, 1, 2…; page is a signed int32 (`92 00 d2 00 00 00 02` = page 2).
- Reply `{0: {id: "name", ...}}`.
- Stop when a page adds nothing: `{0: nil}` (Sekel), empty map, or repeats.
- Max 16 pages. Non-termination, conflicting IDs, duplicate names or an empty map fail the connection.
- 74–83 commands; up to ~20 s per page, so [cached](architecture/watch-identification.md#metadata-cache).
- Unknown names kept for diagnostics; features use only names in `core/protocol/WatchCommand.kt`.

## Packets

| Kind | Shape |
|---|---|
| Write | `{commandId: value}` |
| Read | write `[commandId, arg]` (info reads: `[]`), read `{commandId: value}` |
| Event | `{commandId: value}` on the event characteristic |

One queue per connection; a query holds it across write, read and decode. GATT write completion ≠ physical effect.

## Field maps

- `map_buildinfo`: field number → name; `status_buildinfo`: field number → value. `device_type`, `target_id` resolved by name via the first. See [identification](architecture/watch-identification.md).
- `cap`: fixed field numbers (not command IDs).

| `cap` field | Meaning |
|---|---|
| 21 | Faces: list of `[hands, scaleMask, …]`, `hands` has 1 or 2 entries |
| 1 | Older layout (list of faces, each a list of hands); only if 21 absent |
| 4 | Bool: remote hand data supported |
| 37 | Bool: `datetime` takes 8th field (UTC offset) |

Face 0 = main, 1–2 = subdials. Scale bits: 0 = 0–12, 1 = 0–24, 2 = 0–60, 3 = 0–100, 4 = 0–31 (date), 5 = weekdays. Missing flags = false; malformed optional data disables dial features.

## Button events

`button` payload: `[buttonId, gestureId]`. Buttons: top 0, crown 1, bottom 2.

Gestures: 1 press, 2 long, 3/4/5 double/triple/quadruple press, 6/7/8 double/triple/quadruple long (2/3/4 presses, the last one held), 11 ultra long, 12 long release.

- Firmware detects multi-press; the phone does no timing.
- Held crown sends long, ultra long, release, so a long-press assignment fires on the way to ultra long.
- Release continues a long press; not a standalone gesture.
- Sekel: ultra long only on the crown (~7 s pusher holds sent nothing).
- Unknown codes kept and logged.

## Commands used

Events:

- `button`: see [Button events](#button-events).
- `bat`: `[0, percent]` or `[1, charging 0/1]`.
- `error`: battery level `22` normal, `6` low, `5` critical.

Reads (`[id, arg]`):

- `status_buildinfo`, `map_buildinfo`, `cap`: arg `[]`, reply is a field map.
- `steps_day`: arg `daysAgo` 0–7 → `[count, …, dayOfMonth]`, 2 or 4 ints.

Writes (`{id: value}`):

| Command | Value |
|---|---|
| `vibrator_start` | Odd-length on/off ms list, 1–17 entries, first nonzero. `[150]`; feedback `[150, 100, 150, …]` |
| `vibrator_end` | `0` (diagnostics only) |
| `comp_def` | One mode per face, face order |
| `remote_data` | Flat `[hour, minute, …]` angles 0–359 |
| `remote_data_config` | Flat `[minutes, hour, minute, …]`, one triple per remote slot: how long a value stays shown, then the hand angles shown instead |
| `datetime` | `[y, mo, d, h, mi, s, weekday]` local, Monday = 0; + negated UTC offset (min) if `cap` 37 |
| `timezone` | `[hours, minutes]`, world-time offset forward mod 24 h |
| `alarm` | Flat `[hour, minute, weekdayMask, …]`, ≤ 8; bit 1 = Mon … bit 7 = Sun |
| `stillness` | `[timeout, window, start, end]`; zeros disable (Get moving) |
| `dnd` | `[enabled, startH, startM, endH, endM]` |
| `steps_target` | Int goal |
| `recalibrate` | `true` enter / `false` leave |
| `recalibrate_hand` | `[face, hand, signedSteps]` (preferred) |
| `recalibrate_move` | `[face * 2 + hand, signedSteps]` (fallback) |
| `triggers` | `[top, bottom]` pusher modes: 0 button events, 1 camera shutter, 2 HID media. Not readable back; Camera action only |

`alert_assign` and `onboarding_done`: see [more features](features/more-features.md).

`show_view` is never sent; its presence marks a display watch and hides hybrid features.

`comp_def` modes: 0 date, 1 world time (from `timezone`), 3 remote main, 4 step progress, 5 normal time, 10 remote subdial 1, 28 weekday, 36 remote subdial 2.

`remote_data` pairs: main, subdial 1, subdial 2, then a 4th slot (mode 37, crown double-press complication) the app never writes. Any non-empty even-length prefix is accepted; one pair updates only main (assumed).

`remote_data_config`: per slot `[timeout minutes, fallback hour angle, fallback minute angle]`; the official app (12.15.2) sends `[120, 0, 0]` for temperature, UV and rain and `[60, 0, 0]` by default, before `remote_data`. A watch that never got it reads back zeros, and the Apex (firmware 20180911.01.03) then put a small dial's hand on 0 seconds after showing the value, while still reporting the value and the mode. Read form `[id, []]` returns four triples.

A `comp_def` list shorter than the face count is assumed to change only the listed faces (prefix), based on the tally's single-entry `[3]`/`[5]` on the Sekel. Unverified for 2-entry lists and other models. The dial lock (`DialWriter`) depends on it.

## Never sent

Reset, unbond, firmware. Watches with only the combined `complications` command get clock sync but no dial config (it also carries crown settings).

## Code

- `core/protocol/`: `WatchProtocol.kt` (encoders, UUIDs, map parsing), `WatchCommand.kt`, `WatchButtonEvent.kt`, `WatchBattery.kt`, `MessagePack.kt`.
- `core/connection/WatchSession.kt`; payloads in `core/dial/`, `core/schedules/`, `core/activity/`, `core/calibration/`.
- `android/bluetooth/AndroidWatchTransport.kt`.
