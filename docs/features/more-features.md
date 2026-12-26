# More features

Apex and Jaguar support and related features. Most of it is **not yet verified on hardware**; the Apex connection,
button events and basic writes are. Settings are per watch unless noted.

## Watches

| Topic | Behaviour |
|---|---|
| Kronaby Apex (A1003, BT003) | Android 17 sends no MTU callback → 5 s soft wait; GATT timeouts are reported, not swallowed. The `cap` map declares 24 entries but carries 25, so it is decoded leniently (trailing bytes ignored): main 0–12/0–60, right 0–100 and 1–31 (date), left 0–24 and weekdays, remote data supported. A 0–24-only face shows world time 24-hour automatically. The early `{error: 22}` battery event is buffered until the command map is known. |
| Setup mode | After pairing all hands spin until `{onboarding_done: 1}` (as in joakar/kronaby); sent once per watch on the first connection, and via Watch connection → Finish watch setup. |
| Jaguar Swiss Watch J929/A | Tested model: Jaguar Hybrid Diver Special Edition J929/A. Works: pairing from the app (createBond, retries on status 133), pushers, dials. Hands may spin after pairing until setup mode ends; on the tested Jaguar they stopped by themselves. If the time was not set after pairing: Watch connection → **Set the watch time now**. |
| Fast response | Pusher events can take up to ~2.5 s: the watch requests a 500 ms interval with slave latency 4. After each press the app requests high connection priority for one minute; **Fast response** keeps it permanently (more watch battery). |
| Connection setup | With the app open, high connection priority is also requested for the first 20 s of a connection, so subscriptions, capabilities, clock and the first dial write are not slowed by the 500 ms interval. Background reconnections keep the watch's own interval. |
| First setup | Finishes in the background when the app is left (about a minute on the Apex), then disconnects. |
| Pairing | An unpaired watch (bond state none) is paired through Android before connecting; GATT status 133 is retried up to three times. |
| Several watches | One runtime per watch slot (`KronabyApplication.runtimes`, stable slot IDs). Notifications, calls, Tasker commands and phone alerts go to every connected watch; the mirrored phone alarm rings only on the worn one (see Watch schedules); buttons, dials, profiles and titles are per watch. Any slot can be removed: its runtime ends (`WatchRuntime.close`) and its log and battery warning level go with it, so a later slot with the same ID starts clean. |
| Find watch | Watch connection → Find watch: the watch vibrates (three long buzzes, repeated) for up to two minutes, until a pusher is pressed (that press, including the rest of a hold, runs no action) or it is stopped in the app. |
| Connection statistics | Diagnostics lists, per day of the last 7 days, how often the ready connection was lost (reported by Bluetooth, not app-side closes) and how often the watch became ready, with the GATT status most losses carried (8, 19 and 22 are named). Kept 14 days per watch (`WatchHistoryStore`, under a digest of the address), not part of the log. |
| Battery history | Watch page: the last 10 battery readings (a reading is kept when the warning level changes or a percentage moved by 5) and the day the battery was replaced. That day is set by hand, or by the app when the level is normal again after low or critical on a watch that never reported charging. **Not yet verified on hardware** that an Apex reports normal only after a new battery. |
| Status on the main menu | Under the watch: connected since / last seen (kept per watch across restarts), a running notification pause, a paused phone-out-of-range alert. |
| Diagnostics | Logged: connection steps, GATT status codes, the decoded `cap`, the previous crash's stack trace, why a connection was closed, why Android's background setup failed, why a notification from a selected app was not forwarded (reason only, no notification details). 1000 lines; a cached command map is not logged again on every connection. The page shows the last 300 lines (a full day in one text froze it); saving and sharing carry all. Sharing sends the log as a file from the app's cache (as intent text a day log exceeded Android's limit and crashed). Every share writes a file with a new name and deletes the copy before it, so the app that got an earlier share cannot read a later log; a copy older than an hour is deleted when the app is opened. |

## Actions

Catalogue entries are templates: each tap creates a new instance that lives only on a pusher, with an optional title.
Unassigned instances are removed when the Pushers page opens, unless a profile or macro uses them.

Titles are stored with the watch's actions (`title.<action>` in its settings). Older versions kept one set per watch
slot, shared by every watch saved in it: each watch takes over the slot's titles for the actions it has, once
(`WatchActionStore.adoptTitles`).

| Action | Notes |
|---|---|
| Phone Do Not Disturb | Toggles Android DND; 1 pulse = on, 2 = off, for the state the phone reports after the change (read back for up to 2 s). Android 15+: an app only ends the Do Not Disturb it started itself, so one switched on on the phone or by a schedule stays on: one pulse, and the app says so. |
| Flashlight | Camera torch on/off. |
| Stopwatch / Timer | Phone-side timing (the watch's `stopwatch` command is undocumented). Result on the main hands: hour hand = minutes, minute hand = seconds. Optional live mode updates the hands every second, also when a run starts while the result before is still shown (that result goes at once); a press during it (stop, cancel) counts even while the display's own write is under way. Timer ends with three vibrations: with Android's "Alarms & reminders" consent (Settings → Tools → Permissions) an exact alarm wakes the phone for the end (`WakeAlarm`); without it Android may deliver the alarm some minutes late while the phone sleeps. With the watch away at that moment the app shows and logs a message instead. Disabling or removing the action ends a running timer; a disconnect does not. |
| Dice | d2–d20, result on the hands. |
| Switch dial | Cycles one dial through a list of contents per press; pulses show the position. |
| Stop alarm | Dismisses the phone's ringing alarm and ends the watch's copy. With notification access: finds the alarm by its notification (category alarm, full-screen intent) and uses that notification's own Dismiss button, so the ringing clock app handles it and no app is opened; nothing ringing → nothing done. Without access: sends `AlarmClock.ACTION_DISMISS_ALARM`, which Android may hand to another clock app (Fossify Clock only accepts it for a named alarm). A press while the watch is busy (notification hands) still counts. If the phone's alarm cannot be stopped, the app says so and the watch's copy keeps ringing. |
| Snooze alarm | Snoozes the phone's ringing alarm through its notification's Snooze button (the first of several buttons) and mutes the watch's copy like Stop alarm, also only once the phone's alarm was snoozed. |
| Decline call | Ends the ringing call (`TelecomManager.endCall`, Android 9+, `ANSWER_PHONE_CALLS`); nothing is done unless the phone is ringing (`READ_PHONE_STATE`), and not while another call is in progress (a call waiting), since `endCall` would hang up that call. A press while the watch vibrates for the call still counts. Optionally sends the caller a stored SMS; the number comes from the phone-state broadcast (needs `READ_CALL_LOG`), is held in memory while the phone rings and never stored or logged. A hidden number gets no reply. |
| Time in Morse code | Vibrates the phone's time as four Morse digits (24-hour), one `vibrator_start` pattern per digit; dot length 60–300 ms (default 120). A second press stops it. While it plays, notifications and background writes wait; a failed write ends it. |
| Camera | Opens the camera app. Experimental: writes `triggers` so the side pushers act as camera shutter (1); they then stop sending gestures. |
| Next / previous slide | Phone acts as a Bluetooth HID keyboard (Android 9+) for a laptop; sends arrow keys. Switching the keyboard on (Settings) asks for the Bluetooth permission if it is missing; a start that fails is shown as a toast. |
| Emergency | SMS with a map link to the position, or a direct call (`TelecomManager.placeCall`). The position is a fix taken for the SMS (10 s), else the newest cached one: older than 2 min it is marked as last known with its time, and without any the SMS says that the position is unknown. With SMS chosen the page offers location “all the time”, without which a closed app gets no position. A press while the watch is busy (notification hands, a reminder) still sends or calls; the three confirming pulses wait up to 10 s for a free watch and are sent then in any case. It also works while another action is active (Find phone, Next departure). Only a running tally counter keeps the other gestures, so that counting never calls for help: there only an ultra-long press reaches Emergency (the Sekel sends it from the crown only, and the long press before it resets the counter). Volume held on the same pusher claims nothing: holding on until the ultra-long press calls for help. Emergency numbers (`TelephonyManager.isEmergencyNumber`; `PhoneNumberUtils` before Android 10): Android only lets the phone app call them and opens it with the number instead. The page says so with Call chosen, Save says so for such a number, and a press reports it without confirming pulses. **Not yet verified on hardware.** |
| Macro | Runs several instances in a row with a pause; macros cannot contain macros. After the pause a step waits up to 10 s for a watch that is still busy with the step before (most actions drop a press then), and runs after that in any case. A step whose instance was removed stays in the list, marked "(removed)", and is skipped until it is taken out or the removal is undone. While a macro lists it, its number is not given to a new instance (which would otherwise run in its place). |
| Switch pusher profile | Puts a chosen pusher profile, or the next one in list order (wraps around), on one chosen pusher or on all pushers. On all pushers the switch is confirmed with pulses (the profile's place in the list); on one pusher on the main hands for 1–300 s (default 3): hour hand on 2 (top), 3 (crown) or 4 (bottom), minute hand on the hour mark of the profile's place in the list; a further press within that time shows its profile directly. The gesture that switched is not carried over: a pusher keeps to its new profile (use Mirror on all pusher profiles to keep a switch gesture everywhere). It does not change which watch profile is in use. Not switched while the watch is busy or a mode is active. **Not yet verified on hardware.** |
| Switch watch profile | Uses a chosen watch profile, or the next one in list order (wraps around). The watch confirms with one pulse per place in the list. Like a choice by hand it holds until a time or place rule gives another result. Not switched while the watch is busy or a mode is active. **Not yet verified on hardware.** |
| Tasker / intent | See [automation](automation.md). |
| Pause notifications | Pauses the forwarding of notifications and calls for 15–720 minutes (default 60); a press during a pause ends it. 1 pulse = paused, 2 = forwarding again. |
| Home Assistant | Calls a service (`domain.service`, entity, optional JSON) with the long-lived token from Settings → Home Assistant; entities can be searched. |

- Pusher and gesture lists of an action show per pusher how many of its 9 gestures are assigned (e.g. "Top pusher (2/9 assigned)"), and next to each gesture "(Free)" or "(Taken: action)".
- **Test now** per action.
- A result on the main hands (Stopwatch, Timer, Dice, Switch pusher profile) keeps the phone awake until the hands are
  back (the display lease of temporary faces), so a sleeping phone does not leave it standing. The live display of
  Stopwatch and Timer does not: its hands stand still while the phone sleeps.
- Removing an action, a pusher profile, a watch profile, a selected app or a rule offers **Undo** in a bar at the bottom for 8 seconds; a newer removal replaces the offer. An action copy comes back under its old identity with its settings, pushers (those still free), title and mirroring (`removeModuleWithUndo`); Remove leaves Enabled as it is saved, whatever an unsaved switch on the page says; a profile comes back in its place, and what the deletion changed elsewhere is only put back if it was not edited since.
- Grid of all gestures: the standard view of the Pushers page; switching to the list is remembered.
- **Pusher profiles**: saved layouts with gestures for all three buttons. A name (also of a watch profile) with control characters, e.g. a pasted line break or tab, is refused. Each button uses one profile (`ActiveProfiles`), so the top pusher can use "Work" while the crown and bottom pusher stay on "Home". Edits are saved into the profile each button uses (`ProfileSwitch.follow`); a profile keeps what it holds for buttons that use another. Picked per pusher with the drop-down next to its heading on the Pushers page (in the grid view above the grid), by the Switch pusher profile action, or by a watch profile. **Mirror on all pusher profiles** (per action, off by default) keeps the action on the same gesture in every profile and replaces what another profile has there, after a warning that lists it; switched off, the action stays only in the profiles its pusher uses. The drop-down lists each profile with how many of the pusher's gestures it assigns. On an action's page the profile comes first: saving into a profile the pusher does not use now stores the gesture there only and takes the action off the current buttons. Removing a copied action that another profile still uses only takes it off the current buttons; the copy and its settings stay until no profile uses it. Older one-button profiles and the old "all buttons" choice are read into this model; their time, place and notification rules become watch profiles of the same name. **Not yet verified on hardware.**
- **Watch profiles** (Settings; the one in use is shown and switched on the main menu): a pusher profile per pusher ("Keep current" leaves a pusher as it is), a notification limit, and switching by weekday/time and place (checked every 5 minutes). The end of a time window is not part of it; an end before the start runs overnight and belongs to the day it starts on; the same start and end are 24 hours from the start (00:00–00:00 is the whole day). Used by hand, by the Switch watch profile action or by its rule: the first watch profile whose rules hold is used and stays until another one is; one used by hand (or "Stop using") holds until the rule result changes (the rule result is saved, so restarting the app or phone changes nothing). A rule result is put in use once; changing pushers by hand afterwards stays until the result changes. The pushers of a watch profile are set when switching to it; "Use now" on the one in use sets them again. A pusher picked on the Pushers page or by Switch pusher profile does not change which watch profile is in use. A pusher profile that is deleted leaves those pushers as they are. **Not yet verified on hardware.**
- **Shared by all watch profiles** (Watch profiles page): switches for the watch face and the alarms (`ProfilePart`; both on by default). Switched off, every watch profile holds its own (`WatchProfile.face`: what the three dials show; `WatchProfile.alarms`): putting the watch profile in use writes them, edits are saved into the watch profile in use, and one that has none yet takes over what the watch has (`ProfileSwitch.part`, the owner is stored per watch). With no watch profile in use the watch keeps what it has. A write the watch cannot take yet is repeated when the connection, the watch face or the alarms change, and every 5 s for up to 2 minutes while connected; a list asked for another watch profile that lands after the switch was taken back is replaced by the profile's own; a change made on the face or alarms page meanwhile wins and is saved into the watch profile. The face and alarms pages say which watch profile edits are saved in, or that its own still waits for the watch. What is changed while no watch profile is in use is replaced when one is used again. Alarms only while this app manages them; the mirrored phone alarm (slot 8, while mirrored) is never part of a profile. **Not yet verified on hardware.**
- Pusher profiles and watch profiles are stored per watch: without a selected watch both pages only say that one has to be added or picked.
- Home-screen **cheat-sheet widget**.

## Watch face

- Temperature scales: minute marks, printed 0–100 (100 at minute 50), printed 0–30 (full turn).
- World time on a 24-hour subdial (`twentyFourHour`).
- Day progress, year progress and moon phase on a 0–100 scale, computed on the phone ([watch face](watch-face.md)).
- Home Assistant sensor: a numeric state mapped from "value at 0" to "value at 100" on the printed 0–100 scale, refreshed about once a minute.
- Return-to faces in "Only after temporary displays" offer watch-owned content only; temperature and weather need
  "Managed by this app".
- Home-screen watch: main hands and clock content (time, world time, date, weekday) are computed on the phone; remote
  data shows the hand as last written. The face is saved per watch (`dial.shown`: on change, at most every 10 minutes
  for value-only changes, and on disconnect), so every subdial has its hand when the app opens. Step progress has no
  hand: only the watch counts it. A watch without a saved face shows the time only.

## Notifications

- Hand positions per app (hour and minute hand 1–12) and per person (matched against title / conversation name).
- Vibration pattern per app: presets (long, short–long, heartbeat, rising, SOS) or "on,off,on" in milliseconds.
- Text filters per app ("only if it contains", "ignore if it contains"). Titles and text are read only for apps
  with such rules, kept in memory, never logged.
- A notification arriving while the watch is busy with another write (dial sync, a button action, the pulses of
  another alert) waits up to 10 s instead of being dropped; only the newest one waits, and one removed on the phone
  meanwhile is not sent. Hands still shown for an earlier notification are no such write.
- The Notifications page says when the watch is connected only while the app is open, with a shortcut to Android's
  background permission.
- Remind until read (off by default): a forwarded notification vibrates again every 1–30 minutes, up to 1–10 times,
  while it is still on the phone (its removal ends the reminders, and so does a change of the two reminder
  settings). A round is left out when forwarding would not happen at that moment, also while the watch is away;
  after a reconnect the next round comes again, with the app's number of then. Timed in the app's process, so
  reminders can be late while the phone sleeps. At most eight notifications are followed at once.
- Not while the phone is in use (off by default): nothing is forwarded while the phone's screen is on and
  unlocked (`PowerManager.isInteractive` and no keyguard), so a notification that lights up the lock screen still
  reaches the watch. Also ends a notification waiting for a busy watch and leaves out reminder rounds. Calls are
  not affected. Without a screen lock, screen on counts as in use; during a call started on an unlocked phone the
  phone counts as in use even while the proximity sensor turns the screen off.
- Several watches: notifications and calls vibrate only on the worn watch (**Only on the watch being worn**, on by
  default, shared by all watches; the same guess as for the alarm).
- A watch profile can limit what reaches the watch: everything, calls only, or nothing, while it is in use. For a
  watch profile with a time or place rule this applies only while the rule holds; its pusher profiles stay until
  another watch profile takes over.
- Stronger vibrations: 400/300 ms pulses and the official "Stronger" `vibrator_config` patterns for the watch's own
  alert slots, written only after the switch was changed. One setting for all watches: a change is written to every
  connected one.

## Watch schedules

- Quiet hours can follow the phone's Do Not Disturb (00:00–23:59 while DND is on), which also covers Android's Bedtime mode.
- The phone's next alarm can be copied into watch alarm 8 (not rewritten while the watch is ringing that copy).
  The copy is a weekly alarm for the weekday, so an alarm a week or more away is copied only once it is less than a
  week away (looked for hourly while connected, and at every connection); until then slot 8 holds no copy.
  Stopping or snoozing a watch alarm can stop or snooze the phone's ringing alarm (`alarm` events 4 / 3).
- The watch rings its copy on its own. Observed on Apex, firmware 20180911.01.03: `alarm` event 0, about 24 s of
  `alert` events `[0, 1, hour, minute, second]` every 2.5 s, event 2, a one-minute pause, another 24 s, event 5.
  Neither `vibrator_end` nor a new alarm list ends it (a list written 4 s into the ringing changed nothing).
- Therefore, when the phone's alarm is stopped or snoozed (its notification goes away, or the Stop alarm action), the
  alarm is taken out of `alert_assign` (`[2, 4, 0]`) so the remaining alerts have no vibration slot, then
  `vibrator_end` ends the running buzz. The slot is reassigned when the watch reports event 5, at the latest 150 s
  after the alarm's minute. Until then every other `alert_assign` write (a changed alert slot, the phone-out-of-range
  switch or its pause, a reconnection) leaves the alarm out as well; after a restart of the app every connection
  assigns it again. Needs notification access when the alarm is stopped on the
  phone. **Not yet verified on hardware** that the alerts are silent without the slot.
- Several watches: the copy rings only on the worn watch (**Only on the watch being worn**, on by default, shared by
  all watches). No wear sensor: the worn one is the connected watch that moved last (a pusher press or a rising
  `steps_now` count, remembered across restarts). The others are muted as above when the phone's alarm starts (its
  notification, or the watch's own `alarm` event 0). Without any sign of movement every watch rings.
- While mirrored, the copy (watch alarm 8) is not listed on the Alarms page: it belongs to the phone's clock app, and a
  removed copy came back with the next change of the phone's alarm. The page shows its time under the switch, saving
  keeps it, and seven alarms remain for the page. Switched off, the copy is removed (at the next connection when
  the watch is away, also after a restart); until then slot 8 stays the phone's, and after that it is an alarm like
  the others, also in watch profiles.
- Releasing the alarms (**Manage alarms in this app** off) also ends the copying, with a toast, and nothing is
  written from then on, neither a new copy nor a removal: the copy stays on the watch like the other alarms, slot 8
  stays the phone's, and the next save of the alarms, managed again, removes it.
- Step goal 500–30,000 in steps of 500.

## Phone alerts (shared by all watches)

- Watch left behind: alarm notification when Bluetooth reports a link loss and the watch is still away after 2 minutes (never after app-side disconnects). The phone is kept awake for those 2 minutes so the alarm is not late. Needs notifications allowed for the app: asked when switched on (Android 13+); while they are blocked, a row under the switch opens Android's notification settings.
- Phone out of range: the watch itself vibrates when it loses the phone (`alert_assign` bit `0x10`, only with `cap` field 27). It cannot tell range loss from any other end of the connection. The switch is disabled while a ready watch lacks support (still switchable off); unknown while disconnected.
- Slots of the watch's own alerts: get moving, step goal, phone out of range and alarm each get slot 1–3 (1–3 buzzes; defaults 1, 2, 2, 3; several may share a slot). A change is written at once with all four assignments, also while this app manages none of these alerts: it is the user's own action, like the phone-out-of-range switch, and the section says that it replaces what another app has set. Observed on an Apex, firmware 20180911.01.03 (user report, 2026-12-19): the phone-out-of-range alert in slot 2 also turned the hands to 2. **Not yet verified on hardware**: the hand number of slots 1 and 3, and of the other alerts.
- Phone out of range is paused while the connection keeps dropping (3 losses of a ready connection, the oldest less than 15 minutes ago): `alert_assign` is then written without bit `0x10`, and with it again once that time has passed without another loss. An alarm wakes the phone for that moment (`WakeAlarm`, exact only with the "Alarms & reminders" consent, otherwise up to some minutes late); the time is also checked whenever the watch reports something. Switching the alert off and on ends the pause. Seen with a low Apex battery: a loss every 30–60 s, each with the alert's buzz.
- Low watch battery: the watch pulses (1–5, default 4; optional hand position like low phone battery) when it reports a low or critical level (Apex: `error` 6 / 5; watches reporting a percentage: 15 % or less while not charging). Once per step down, again only after a normal level (25 % or more), remembered across restarts because a weak watch reconnects and reports again and again.
- The watch's own alerts get their vibration slots on every connection while this app manages alarms (or mirrors the phone's next alarm), get moving or the step goal, or the phone-out-of-range alert is on (`alert_assign`: get moving one buzz, step goal two, alarm three). Without a slot they stay silent, and nothing else sets them on a watch that never met the official app.
- Drink and move reminders (Settings → Reminders): pulses every 15–240 minutes inside a chosen part of the day (the first one an interval after the start hour, or **First one after** minutes after it — hourly with 50 reminds at ten to every hour; with the "Alarms & reminders" consent an exact alarm wakes the phone for each one). Optionally the main hands point to chosen dial numbers for as long as
  notification hands are shown (display owner `REMINDER`). Silent in the watch's quiet hours and the phone's Do Not Disturb; with several
  watches only the worn one is reminded (the notifications' **Only on the watch being worn** switch). The move reminder is left out when the watch reported a rising step count
  (`steps_now`) within the last interval. Without the consent timed in the app's process: a reminder more than 5 minutes late (the phone
  slept) is left out. Drink and move due together come one after the other; a busy watch is waited for up to 10 s,
  then the reminder is left out. Notifications wait only for a reminder's pulses, not its hands. A press with an action ends the hands ([notifications](notifications.md)). Watches without remote hands (`remote_data`, `comp_def`) get only the pulses.
- Low phone battery: three pulses at the threshold while not charging. Android's battery reports are followed only while this alert is on. With the watch away at the threshold, the pulses come with the first battery report after it is ready again.
- Hourly chime: one pulse every full hour, or with **Chime in Morse code** the hour as Morse digits (24-hour, no leading zero, one pattern per digit); silent in watch quiet hours and phone DND. With Android's "Alarms & reminders" consent (`SCHEDULE_EXACT_ALARM`, offered under the switch) an exact alarm wakes the phone on the hour (`ChimeAlarm`, re-armed after a restart or update). Without it an in-app timer is used, which stands still while the phone sleeps; a chime more than 2 minutes late is skipped. Logged: chime sent, or why not.
- Hand position for low phone battery and the hourly chime: hour and minute hand 1–12 each (0 = off), set under the alert. With one set, the alert is queued and shown like a reminder: pulses, then the main hands for *Show hands for* seconds, then back. A watch busy for more than 10 s gets the pulses without the hands. Left behind has none: the watch is out of reach by then. The watch's own alerts point to their slot number (see above).
- While hands are shown after a notification, a reminder or an alert, the phone is kept awake (the display lease of temporary faces, released with the restore), so a sleeping phone does not leave them standing.
- An exact alarm for a reminder or the chime keeps the phone awake until what it started has ended (`AlertWakeLock`, at most 150 s); with nothing to send (no watch, quiet hours, Do Not Disturb) it is let go at once.

## App

- Designs: Original (default, follows system light/dark), AMOLED black, White.
- English, German and Swedish. Android 13+: language choice under Settings (also Android's App languages); older versions follow the phone.
- Quick Settings tile "Watch notifications": forwarding on/off for every watch, with the number of connected watches. During a pause it shows until when, and a tap ends the pause.
- Permissions (Settings → Tools): every permission and special access with its state and what it is for. A row asks for a missing runtime permission (after a refusal it opens the app's Android settings) or opens the Android screen for the access. Nothing is requested on opening the page.
- Settings export/import: all preferences as plain JSON, so a restore is complete. The file holds every token, password
  and webhook URL unencrypted (Home Assistant, MQTT, IFTTT, webhooks, automation); the export row says so. An import
  never switches Automation on: see [automation](automation.md#settings-import).
- Copy settings from another saved watch (Settings): replaces the shown watch's buttons, profiles, action settings,
  action titles and dials with the other watch's. What describes the shown watch stays: schedules (stored as what the watch was
  last sent), activity settings and step readings, habit history, tally count, the camera pusher mode, the last shown face, the
  lost-watch place and bookmarks. Nothing is written to the watch by the copy itself; Managed dials are written on
  the next connection. The app restarts afterwards.
- Activity: a bar chart of the last 14 days of step readings with the goal as a line, and the average of the last
  seven readings.
- Scroll position kept per page; location after connection loss also in the background ("allow all the time").
- The Notifications page's app list is read in parallel and kept while the app is on screen, so the page opens at once
  on the next visit; unchanged apps are not read again.
