# Button assignments

A trigger is `(button, gesture)` ([gestures](../protocol.md#button-events)); an assignment binds it to one module, per watch.

- Long press release isn't offered (it continues a long press).
- A module can have several triggers; a trigger belongs to one module. Duplicates are rejected with a toast.
- The buttons can change under an open action page (a profile switch by Test now, a pusher or a rule). Once the action
  is no longer on the gesture the page was opened with, that gesture counts as a new, unsaved choice: Save puts the
  action on it in the buttons as they are now, or is refused with the toast when another action has it; Test now and,
  for an original, Remove are offered again after saving.
- Matching is exact. Long-press volume repeats until release of the same button.
- An active mode (tally) gets every event first, including its exit gesture. Of the other actions only
  Emergency still gets its gesture, unless the mode uses that gesture itself (`WatchFeature.claims`).
- Unassigned removes only that binding; module, settings, other triggers and state stay.
- Disabled modules keep assignments but can't be started.
- Copies have their own triggers ([overview](overview.md#identities-and-copies)).
- Bindings, Enabled and settings save in one edit. The old single-trigger format migrates on load; an explicitly empty new collection wins, so removed triggers don't come back.
- Crown ultra long press shows a warning: the official app, if connected, runs Find Phone on it.

## Code and tests

- `core/actions/ActionAssignment.kt`: `WatchAction`, `ActionTrigger`, `ActionAssignment`.
- `android/persistence/AssignmentCodec.kt`, `WatchActionStore.kt`.
- `android/ui/actions/AssignmentScreens.kt`, `PushersScreen.kt`, `ModuleDraft.kt`.
- Tests: `AssignmentCodecTest`, `ModuleDraftTest`, `ModuleDispatchTest`.
