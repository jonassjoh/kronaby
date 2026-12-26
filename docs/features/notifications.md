# Notifications

## App notifications

- Phone-wide: selected launcher apps, each with a number 1–12 for pulses and hour hand (one `vibrator_start` pattern holds at most 17 entries = 9 pulses; more are sent as two patterns). Closed-app forwarding needs [background operation](../architecture/connection.md#background-operation).
- App list hides apps Android blocks from notifying (Android 13+, target 33+, no `POST_NOTIFICATIONS`); selected apps stay listed.
- Needs notification access: switching on without it opens Android's access settings; the switch is on only with access, rechecked on resume.
- Forwarded: importance Default+ (option to include low). Never ongoing, group summaries, local-only, suspended apps, other profiles, own notifications.
- Follow phone DND (default on): suppress when interruption filter ≠ "all".
- Dedup: 128-key in-memory history; repeats, older updates and only-alert-once updates ignored.
- One alert per 5 s globally; extras dropped. No replay after reconnect, restart or quiet hours.
- Delivery: one `vibrator_start` pattern (150 ms pulses, 100 ms gaps). Session, access, DND and quiet hours rechecked before writing; busy states (module, calibration, schedule write) suppress. Failed write → normal disconnect, no retry.

## Pause

- Pause on the Notifications page (30 min, 1, 2, 4, 8 hours, or until 6 in the morning by the phone's clock, also when the clocks change that night), by the Pause notifications action, ended there, by the action or by the Quick Settings tile. The page, the main menu and the tile show a pause while notifications or calls are forwarded. Stored as an end time (`paused.until`), so it survives a restart and ends by itself.
- While paused: no notifications (reason `PAUSED`), no call pulses or hands, no reminder rounds. Phone alerts and drink/move reminders are not affected.

## Check per app

- Last notification: when it came and what became of it (forwarded, or why not), with the user's rule that moved the minute hand. Forwarded is said once the watch has taken the pulses; a failed write and a watch out of range show as not connected. In memory only, per watch slot; nothing of the notification itself. Updates of a card already seen, ongoing notifications and group summaries are not counted.
- Send to the watch now: the app's pattern or pulses and hands once, ignoring Do Not Disturb, quiet hours, a pause and the phone being in use. Hands still shown by an earlier test or notification are replaced. While the watch is busy with another write the test waits up to 10 s, like a notification; another tap replaces a test that waits. When nothing was sent, a message says why (watch not connected, or watch busy) and the log gets one line with the reason, never the app.
- Try the rules: a made-up name and text show which rule fits (`ruleFor`), the minute hand, and whether the text filter would hold it back; a tap sends that result to the watch. What is typed is not saved.

## Incoming calls

- Off by default; requests `READ_PHONE_STATE`. Own 1–9 pulses (at most 2.15 s, within the 3 s repeat); shares quiet hours and DND.
- On ringing: pulse every 3 s, max 30 within 90 s, each rechecking state. Stops on answer, end, lost permission, DND, quiet hours, settings change, disconnect. Duplicate broadcasts don't restart it; no catch-up after suspension.
- Doesn't silence calls; see [Quiet ringing calls](phone-controls.md#quiet-ringing-calls).
- Hands: hour and minute hand 1–12 each (0 = off). Shown after the first pulses and kept while the phone rings (display owner `NOTIFICATION`), put back when ringing ends or after 90 s. None while the watch is busy or the display is taken. They replace a notification's hands; a notification forwarded while they show only pulses.
- Call rules: plain text or, switched on per rule, a regular expression, with a minute-hand number; found case-insensitively like app rules in the caller's names (a rule equal to a name first). Listed by minute-hand number; the order stands still while they are on screen. The name comes from the phone app's call notification (category `call`: title, conversation title, sub text), read only while calls are forwarded and a call rule exists; needs notification access. The number is matched too where Android reports it (call-log permission, asked for by Decline call). A name that arrives after ringing started moves the hands with the next pulses. Held in memory until that notification goes; never stored or logged.
- **Not yet verified on hardware**: the hands during a call, and that the phone app's call notification reaches the listener in time.

## Phone quiet hours

Start days + start/end time. A period belongs to its start day and crosses midnight if end < start. End exclusive; no days = paused; equal times rejected. Phone zone, DST-aware. Affects only forwarding and call pulses.

## Watch quiet hours

- `dnd` = `[enabled, startHour, startMinute, endHour, endMinute]`; daily, watch clock, independent of phone quiet hours.
- Shown only if `dnd` is advertised (absent on a captured Sekel map); hidden on display watches.
- Draft Off, 22:00–06:00; can't be read back. Written only on Save/resend, never on connect; stored after write and prefs commit.
- Which watch alerts it silences is unknown.

## Permissions and data

| Feature | Permission |
|---|---|
| App notifications | `BIND_NOTIFICATION_LISTENER_SERVICE` |
| Incoming calls | `READ_PHONE_STATE` |
| Call rules | `BIND_NOTIFICATION_LISTENER_SERVICE`; `READ_CALL_LOG` for the number |

Listener reads only package, key, post time, flags, ranking; never content or contacts, except as stated for rules, text filters and call rules. No call logs read; numbers only for the Decline call SMS reply (see more-features). Keys in memory only, not logged.

## Limits

Unverified on hardware: delivery, pulse feel, listener lifecycle, SIM setups, `dnd` effect. Android may restrict listeners on low-RAM devices and work profiles.

## Code

- `core/notifications/NotificationPolicy.kt`, `core/schedules/WatchSchedules.kt` (`WatchQuietHours`).
- `android/notifications/`: `WatchNotificationListener.kt`, `NotificationRelay.kt`, `CallAlertRelay.kt`, `PhoneCallStateReceiver.kt`, `NotificationAccess.kt`, `NotificationSettingsStore.kt`, `InstalledAppRepository.kt`.
- `android/schedules/ScheduleController.kt`; `android/ui/notifications/NotificationsScreen.kt`.
- Tests: `NotificationPolicyTest`, `WatchSchedulesTest`, `WatchProtocolTest` (shared); `NotificationRelayTest`, `CallAlertRelayTest`, `InstalledAppRepositoryTest`, `ScheduleControllerTest` (Android).

## App number and rules

- Every selected app has one number 1–12: the hour hand points to it and the watch pulses that many times. A newly
  added app takes the lowest free number. Numbers above 9 go out as two patterns one after the other (11 = 6 + 5).
- After the pulses the main hands show the number for *Show hands for* seconds (3–60, default 8) and then return.
  The minute hand is the app's own (0 = 12) unless a rule sets it.
- Hands that still show do not hold up the next notification, call or test: it pulses at once and its hands
  replace them. The dial is put back once, by whoever showed last. Only pulses and hand writes are waited for.
- A press that has an action ends the hands (`PressQueue`): the dial is put back, then the action runs. During
  the pulses it waits for their end and no hands follow. Presses wait in their order for up to 10 s, then they
  are dropped (logged). The same goes for the hands of reminders and phone alerts.
- Emergency, Stop alarm, Snooze alarm, Quiet ringing calls, Decline call and Remember this place run at once and
  end the hands too.
- A press without an action leaves the hands. A ringing call keeps its hands; an action waits only for its
  pulses. **Not yet verified on hardware.**
- Rules per app: a name or word with a minute-hand number and a scope (name and text, name only, text only),
  read as plain text or, with *Regular expression* switched on for the rule, as a regular expression. Found
  case-insensitively anywhere in the value, first in the notification's title, conversation title and sub text
  (mail apps name the account there) — a rule equal to one of them before the others — and then in the message
  text without its title. The first rule that fits moves the minute hand. Listed, stored and tried by minute-hand
  number; a new rule takes the lowest free one and is plain text.
- Regular expressions use RE2 syntax (RE2/J): matching takes time in proportion to the text and the size of the
  expression, and that size is limited (1000 steps; usual rules have 10–50), so no rule can hold up the app.
  Lookahead, lookbehind and backreferences are not supported; an expression that is not valid, uses them or is
  too large is refused when switched on and never fits. `\b` and `\w` take only a–z, 0–9 and _ as letters, so
  `\bÅsa\b` does not fit "Åsa"; `\pL` is any letter.
- Rules saved before they could be regular expressions stay plain text.
- Selected apps are listed by their number, lowest first; the order stands still while an app's block is open.
- *Hands point to the app number* (per app, on for a newly added app): switched off, the app only pulses, the
  hands stay on the time and nothing of its notifications is read for rules.
- Settings from before the app number: the pulses are the number, so the watch vibrates as often as before. An app
  with neither hands nor rules set starts with its hands switched off. A rule's own hour hand is gone.
- Titles, sub text and text are read only for selected apps with rules or a text filter, held in memory, never
  logged.
- Removing an app from the list drops everything set for it (number, hands, rules, text filter, pattern); Undo
  brings it all back. Added again later, it starts like a new app.
