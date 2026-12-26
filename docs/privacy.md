# Privacy policy

_Last updated: 2026-12-22_

Kronaby Unofficial ("the app") is an independent, open-source companion app for Kronaby hybrid watches. No user accounts, analytics, advertising or server of its own. The developer receives no data from the app.

## Data stored on your phone

In the app's private storage, excluded from Android cloud backups and phone-to-phone transfers:

- Saved watches: names, Bluetooth addresses, reported model, firmware and capabilities
- Settings: button assignments and profiles, watch-face choices, alarms, quiet hours, selected notification apps
- Activity: step counts read from the watch, habit and tally counts
- Watch history: the watch's battery readings, when it connected and lost the connection (14 days) and when it was last seen. Included in a settings export.
- Diagnostic log: only if you turn on keeping it for 24 hours. It holds what the app did, such as button presses, the watch traffic and profile names, and is written to leave out notification content, Bluetooth addresses and credentials; error messages and the last crash are included as reported. A copy made for sharing is removed the next time the app is opened, an hour or more later.
- Location, only if you use these features: places saved with *Remember this place*, the phone's location when the watch connection is lost unexpectedly (*Location after connection loss*), and places set for watch profiles
- Emergency action: the phone number and message you enter
- Webhook, IFTTT, MQTT and Home Assistant settings you enter, including URLs, headers, keys, tokens, broker addresses, usernames and passwords. Stored as entered in plain app storage, not separately encrypted.

## Permissions

All permissions except Bluetooth are optional and requested only when you turn on a feature that needs them.

| Permission | Used for |
|---|---|
| Bluetooth (nearby devices) | Finding and connecting to your watch |
| Location | Scanning for watches on Android 11 and older; *Remember this place*, *Location after connection loss*, place-based watch profiles, the position in an emergency SMS |
| Location all the time (background) | If you allow it: *Remember this place*, *Location after connection loss*, place-based watch profiles and the emergency SMS position while the app is closed |
| Notification access | Vibrating the watch for notifications from apps you choose; quieting a ringing call; stopping the phone's alarm. Title, text and account are read only for apps with rules or text filters, and the caller's name on a call notification only for call rules. Notification content is held in memory, not stored or sent anywhere. |
| Calendar | Only for the dial content Next calendar event: the start time of the next event is read. Titles, places and guests are not read; nothing is stored or sent. |
| Phone state | Detecting incoming calls for call alerts and the Decline call action. Contacts are not read. |
| Ending calls, call log | The Decline call action and call rules. The call log permission is what lets Android report the number of the ringing call; it is used for the optional SMS reply and for matching call rules, held in memory while the phone rings and never stored. The call log itself is not read. |
| SMS, phone calls | The emergency action; the optional SMS reply of the Decline call action |
| Notifications | The *Watch left behind* alert |
| Do Not Disturb access, audio settings | Find phone, mute/unmute phone |
| Health Connect (write steps) | Exporting step counts to Health Connect when you ask for it |
| Companion device, background, start at boot, wake lock | Keeping the watch connected in the background, if you enable it |
| Alarms & reminders (exact alarms) | Waking the phone on the full hour for the hourly chime, for drink and move reminders and for the end of a timer, if you allow it |
| Internet | The network features below |

## When data leaves your phone

Only when you use these features:

- **Weather, UV and sunrise/sunset:** your city search and the selected city's coordinates go to [Open-Meteo](https://open-meteo.com/en/terms).
- **Next departure:** stop searches and journey queries go to SL (Storstockholms Lokaltrafik).
- **Webhooks and IFTTT:** the requests you configure, including any credentials, go to the addresses you choose. Plain HTTP is unencrypted.
- **MQTT:** the messages you configure, including username and password, go to the broker you enter. Without TLS they are unencrypted.
- **Home Assistant:** requests, including your access token, go to the address you enter.
- **Emergency action:** an SMS with your message and a map link to your position, or a call, to the number you enter.
- **Decline call:** with the SMS reply on, your reply text goes by SMS to the caller's number.
- **Automation:** apps holding your automation token can send commands; the *Tasker / intent* action shows button presses to all apps on the phone, or only to the receiving app you choose for it.
- **Opening a saved place** passes its coordinates to the map app you choose.
- **Health Connect:** step counts you export are written to Health Connect on your phone and governed by its settings.
- **Diagnostics:** nothing is sent automatically. If you save or share an export, you choose the recipient.
- **Settings backup:** the export file includes your credentials and the automation token; you choose where it is saved.

These services receive normal connection information such as your IP address and handle it under their own privacy policies.

## Deleting data

Turn off individual features in the app, or revoke permissions in Android settings. To delete all app data, use Android *Settings → Apps → Kronaby Unofficial → Storage → Clear storage*, or uninstall the app. This does not change settings already written to the watch.

## Children

The app is not directed at children.

## Changes and contact

Changes are published in this file in the project repository, with the update date above. Questions: open an issue at <https://github.com/jonassjoh/kronaby/issues>.
