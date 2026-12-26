# Automation (Tasker, Automate, MacroDroid)

Off by default: Settings → Automation (Tasker).

## Watch → other apps

Button module **Tasker / intent** sends the broadcast `io.github.jonassjoh.kronaby.BUTTON` with extras
`button` (`top`, `crown`, `bottom`), `gesture` (`press`, `double_press`, `long_press` …) and `copy` (module copy number).
Tasker: Event → System → Intent Received, action `io.github.jonassjoh.kronaby.BUTTON`.
Run as a step of a Macro, it reports the pusher and gesture the instance itself is on, not the macro's (`top` and
`press` when it is on none).

- **Receiving app** set: only that app gets the broadcast, with the extra `key` (random, made when the app is chosen).
  A profile that compares it runs for real presses only. Another app gets another key.
- Every app (default): any app can receive the broadcast and send the same one, so there is no key. Don't bind anything
  to it that other apps must not trigger.
- The key is stored unencrypted with the action's settings and is part of a settings export.

## Other apps → watch

Broadcast with **Package `io.github.jonassjoh.kronaby`** (Android only delivers manifest broadcasts to a named package)
and the extra `token` from the settings page. Extras may be text. Watch must be connected.

- Automation off: the broadcast is dropped unread.
- Wrong token: nothing happens.
- Diagnostics logs both, together at most one line a minute, and only while the app already runs.
- Invalid extras, also ones the app cannot read: nothing happens; Diagnostics logs it.
- Sent without the package (the field is optional in the sending app): the broadcast does not reach this app, but
  every app that listens for the action can read the token. Set a new token afterwards (**New token**); the settings
  page says so.

`WATCH_DND` and `ALARM` only change a setting this app manages on that watch (**Manage … in this app**, see
[alarms](alarms.md)). Otherwise the command is refused and logged: a save would replace what the watch has.

| Action | Extras |
|---|---|
| `io.github.jonassjoh.kronaby.VIBRATE` | `pulses` 1–9 (default 1) |
| `io.github.jonassjoh.kronaby.WATCH_DND` | `enabled` true/false, optional `start`/`end` `HH:MM` (default: saved times). Saves watch quiet hours. |
| `io.github.jonassjoh.kronaby.SHOW` | `hour`/`minute` main-dial positions as minute marks 0–59 (0 = 12 o'clock), `value1`/`value2` 0–100 % on subdial 1/2, `seconds` 1–60 (default 10). Needs Temporary displays on the watch face. Unset main hands show the current time; writing `value2` also sets subdial 1 (`value1`, default 0). |
| `io.github.jonassjoh.kronaby.ALARM` | `slot` 1–8, `time` `HH:MM`, `days` `daily`/`weekdays`/`weekend`/`mon,tue,…` (a day is its English name or the first letters of it, at least two; other words are refused), `enabled` (default true). `enabled=false` keeps the slot but switches it off. |

## Settings import

The author of a settings file knows its token, so an import never makes the phone accept a token it did not accept
before. Automation stays on only if it is on with the same token already. Otherwise the token is taken over with the
switch off; the import says so, and the user switches it on again in Settings.

## Phone Do Not Disturb

- Button module **Phone Do Not Disturb on / off**: toggles Android DND (priority only ↔ all). One pulse = on, two = off.
  Needs Do Not Disturb access.
- Watch quiet hours → **Follow phone Do Not Disturb**: phone DND on → watch `dnd` 00:00–23:59; off → saved quiet hours
  (or off). Transient writes, retried for ~15 s while the watch is busy. Only while this app manages quiet hours.

Unverified on hardware: everything above.
