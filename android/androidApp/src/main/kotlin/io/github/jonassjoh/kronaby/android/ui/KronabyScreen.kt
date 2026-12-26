package io.github.jonassjoh.kronaby.android.ui

import android.os.SystemClock
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jonassjoh.kronaby.android.R
import io.github.jonassjoh.kronaby.android.app.WatchRuntime
import io.github.jonassjoh.kronaby.android.persistence.ModuleConfiguration
import io.github.jonassjoh.kronaby.android.schedules.ManagedSchedule
import io.github.jonassjoh.kronaby.android.ui.actions.LocalModuleTitles
import io.github.jonassjoh.kronaby.android.ui.actions.ModuleDraft
import io.github.jonassjoh.kronaby.android.ui.actions.ModuleDraftSaver
import io.github.jonassjoh.kronaby.android.ui.actions.ModuleScreen
import io.github.jonassjoh.kronaby.android.ui.actions.PushersScreen
import io.github.jonassjoh.kronaby.android.ui.actions.moduleTitle
import io.github.jonassjoh.kronaby.android.ui.activity.HealthStepsScreen
import io.github.jonassjoh.kronaby.android.ui.activity.rememberActivityEditor
import io.github.jonassjoh.kronaby.android.ui.calibration.CalibrationScreen
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionPage
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionStyle
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionTheme
import io.github.jonassjoh.kronaby.android.ui.diagnostics.ButtonTestScreen
import io.github.jonassjoh.kronaby.android.ui.diagnostics.DiagnosticsScreen
import io.github.jonassjoh.kronaby.android.ui.diagnostics.WatchConnectionScreen
import io.github.jonassjoh.kronaby.android.ui.dial.rememberWatchFaceEditor
import io.github.jonassjoh.kronaby.android.ui.notifications.NotificationsScreen
import io.github.jonassjoh.kronaby.android.ui.schedules.rememberAlarmEditor
import io.github.jonassjoh.kronaby.android.ui.schedules.rememberMovingEditor
import io.github.jonassjoh.kronaby.android.ui.schedules.rememberWatchQuietEditor
import io.github.jonassjoh.kronaby.android.ui.settings.LicencesScreen
import io.github.jonassjoh.kronaby.android.ui.settings.LostWatchScreen
import io.github.jonassjoh.kronaby.android.ui.settings.NoticeDocument
import io.github.jonassjoh.kronaby.android.ui.settings.NoticeScreen
import io.github.jonassjoh.kronaby.android.ui.settings.PermissionsScreen
import io.github.jonassjoh.kronaby.android.ui.settings.PrivacyScreen
import io.github.jonassjoh.kronaby.android.ui.settings.ProfilesScreen
import io.github.jonassjoh.kronaby.android.ui.settings.SettingsScreen
import io.github.jonassjoh.kronaby.android.ui.settings.WatchDetailScreen
import io.github.jonassjoh.kronaby.android.ui.settings.WatchProfilesScreen
import io.github.jonassjoh.kronaby.android.ui.shell.CompanionShell
import io.github.jonassjoh.kronaby.android.ui.shell.LocalUndo
import io.github.jonassjoh.kronaby.android.ui.shell.MainMenu
import io.github.jonassjoh.kronaby.android.ui.shell.PageSaveAction
import io.github.jonassjoh.kronaby.android.ui.shell.UndoOffers
import io.github.jonassjoh.kronaby.android.ui.shell.WatchProfilePicker
import io.github.jonassjoh.kronaby.android.ui.watch.clockTime
import io.github.jonassjoh.kronaby.android.ui.watch.dayAndTime
import io.github.jonassjoh.kronaby.core.actions.ActionTrigger
import io.github.jonassjoh.kronaby.core.actions.WatchAction
import io.github.jonassjoh.kronaby.core.connection.SessionState
import io.github.jonassjoh.kronaby.core.profiles.ProfilePart
import io.github.jonassjoh.kronaby.core.protocol.WatchButton
import io.github.jonassjoh.kronaby.core.protocol.WatchGesture
import kotlinx.coroutines.delay

private const val DISCARD_WINDOW_MILLIS = 3_000L

private enum class Destination {
    MENU,
    WATCH_FACE,
    PUSHERS,
    MODULE,
    MODE,
    NOTIFICATIONS,
    SETTINGS,
    DIAGNOSTICS,
    DIAGNOSTIC_DETAILS,
    BUTTON_TEST,
    ALARMS,
    GET_MOVING,
    ACTIVITY,
    CALIBRATION,
    WATCH_QUIET_HOURS,
    PRIVACY,
    LICENCES,
    NOTICE,
    WATCH_DETAIL,
    LOST_WATCH,
    HEALTH_STEPS,
    PROFILES,
    WATCH_PROFILES,
    PERMISSIONS,
}

@Composable
fun KronabyScreen(
    model: WatchRuntime,
    onBackgroundChange: (Boolean) -> Unit,
    onReconnect: () -> Unit,
    onScan: () -> Unit,
    onKnownDevices: () -> Unit,
    onShare: () -> Unit,
    onSave: () -> Unit,
) {
    var destination by rememberSaveable { mutableStateOf(Destination.MENU) }
    var watchAddress by rememberSaveable { mutableStateOf<String?>(null) }
    var privacyOrigin by rememberSaveable { mutableStateOf(Destination.SETTINGS) }
    var notice by rememberSaveable { mutableStateOf(NoticeDocument.ANDROIDX) }
    var selectedActionName by rememberSaveable { mutableStateOf(model.modules.first().action.name) }
    val requestedAction = runCatching {
        WatchAction.valueOf(selectedActionName)
    }.getOrDefault(model.modules.first().action)
    val context = LocalContext.current
    var originalButton by rememberSaveable { mutableStateOf<WatchButton?>(null) }
    var originalGesture by rememberSaveable { mutableStateOf<WatchGesture?>(null) }
    var draft by rememberSaveable(stateSaver = ModuleDraftSaver) {
        mutableStateOf(ModuleDraft(null, WatchGesture.PRESS))
    }
    val buttonProfiles by model.profiles.collectAsStateWithLifecycle()
    val profilesInUse by model.activeProfiles.collectAsStateWithLifecycle()
    val mirroredActions by model.mirrored.collectAsStateWithLifecycle()
    val watchProfiles by model.watchProfiles.collectAsStateWithLifecycle()
    val watchProfileInUse by model.activeWatchProfile.collectAsStateWithLifecycle()
    val sharedParts by model.sharedParts.collectAsStateWithLifecycle()
    // Where edits on the watch face or alarms page go, when watch profiles keep their own.
    val scheduleState by model.schedules.state.collectAsStateWithLifecycle()
    val partOwners by model.partOwners.collectAsStateWithLifecycle()
    val partNote: @Composable (ProfilePart) -> String? = { part ->
        // Alarms not managed by this app are not part of a watch profile.
        if (part in sharedParts ||
            (part == ProfilePart.ALARMS && !scheduleState.manages(ManagedSchedule.ALARMS))
        ) {
            null
        } else {
            // Also the key the page drafts start over on: when the watch profile's own part is on the watch, not
            // when the profile is switched (its part may still wait to be written).
            when (val inUse = watchProfileInUse) {
                null -> stringResource(R.string.profile_part_no_profile)
                partOwners[part] -> stringResource(R.string.profile_part_saved_in, inUse)
                else -> stringResource(R.string.profile_part_waiting, inUse)
            }
        }
    }
    // Gestures of other actions that mirroring would replace (profile, action), shown before saving.
    var mirrorReplaces by remember { mutableStateOf<List<Pair<String, WatchAction>>>(emptyList()) }
    var mirrorConfirmed by remember { mutableStateOf(false) }
    // The profile the action page saves into when it is not the one the chosen pusher uses now.
    val draftProfile = draft.profile?.takeIf { !draft.mirror }
        ?.takeIf { name -> draft.button?.let { profilesInUse.of(it) != name } == true }
        ?.let { name -> buttonProfiles.firstOrNull { it.name == name } }
    var editorGeneration by rememberSaveable { mutableStateOf(0) }
    val module = model.modules.singleOrNull { it.action == requestedAction } ?: model.modules.first()
    val selectedAction = module.action
    val editor = key(module, editorGeneration, model.moduleDataGeneration) { module.rememberEditor() }
    val state by model.state.collectAsStateWithLifecycle()
    val faceEditor = if (destination ==
        Destination.WATCH_FACE
    ) {
        rememberWatchFaceEditor(model.watchFace, state, partNote(ProfilePart.WATCH_FACE))
    } else {
        null
    }
    val faceState by model.watchFace.state.collectAsStateWithLifecycle()
    val pageEditor = when (destination) {
        Destination.ALARMS -> rememberAlarmEditor(model.schedules, state, partNote(ProfilePart.ALARMS))
        Destination.GET_MOVING -> rememberMovingEditor(model.schedules, state)
        Destination.ACTIVITY -> rememberActivityEditor(model.activity, state)
        Destination.WATCH_QUIET_HOURS -> rememberWatchQuietEditor(model.schedules, state)
        else -> null
    }
    // The gesture the page was opened with, as long as the action is still on it: a profile switch under the open
    // page (Test now, a pusher, a time or place rule) can give that gesture to another action.
    val previous = originalGesture?.let { gesture -> originalButton?.let { ActionTrigger(it, gesture) } }
        ?.takeIf { opened -> state.assignments.any { it.trigger == opened && it.action == selectedAction } }
    val moduleEnabled = state.moduleEnablement.isEnabled(selectedAction)
    // A profile choice only counts when it is not the one the chosen pusher uses anyway.
    val dirty = draft.copy(profile = draftProfile?.name).isDirty(
        previous,
        moduleEnabled,
        selectedAction in mirroredActions,
    ) ||
        editor.dirty
    val unsaved = (destination == Destination.MODULE && dirty) || faceEditor?.dirty == true ||
        pageEditor?.dirty == true
    var discardArmedAt by remember { mutableStateOf<Long?>(null) }
    val undo = remember { UndoOffers() }
    val resources = LocalResources.current

    fun showSaved() = Toast.makeText(context, R.string.saved, Toast.LENGTH_SHORT).show()

    fun back() {
        destination = when (destination) {
            Destination.PRIVACY -> privacyOrigin

            Destination.LICENCES -> Destination.SETTINGS

            Destination.NOTICE -> Destination.LICENCES

            Destination.MODE -> Destination.MODULE

            Destination.MODULE -> Destination.PUSHERS

            Destination.DIAGNOSTICS, Destination.DIAGNOSTIC_DETAILS, Destination.BUTTON_TEST, Destination.GET_MOVING,
            Destination.CALIBRATION,
            Destination.WATCH_QUIET_HOURS,
            Destination.WATCH_DETAIL,
            Destination.LOST_WATCH,
            Destination.HEALTH_STEPS,
            Destination.PROFILES,
            Destination.WATCH_PROFILES,
            Destination.PERMISSIONS,
            -> Destination.SETTINGS

            else -> Destination.MENU
        }
    }
    fun openModule(action: WatchAction, button: WatchButton?, gesture: WatchGesture? = null) {
        selectedActionName = action.name
        originalButton = button
        originalGesture = gesture
        val used = state.assignments.filter { it.trigger.button == button }.map { it.trigger.gesture }.toSet()
        val initialGesture = gesture ?: WatchGesture.entries.firstOrNull {
            it != WatchGesture.LONG_PRESS_RELEASE && it !in used
        } ?: WatchGesture.PRESS
        draft = ModuleDraft(
            button,
            initialGesture,
            state.moduleEnablement.isEnabled(action),
            mirror = action in model.mirrored.value,
        )
        editorGeneration++
        destination = Destination.MODULE
    }
    BackHandler(enabled = destination != Destination.MENU) {
        // The first Back on a page with unsaved changes only warns; a second one soon after discards them.
        val now = SystemClock.elapsedRealtime()
        val armedAt = discardArmedAt
        if (unsaved && (armedAt == null || now - armedAt > DISCARD_WINDOW_MILLIS)) {
            discardArmedAt = now
            Toast.makeText(context, R.string.unsaved_back, Toast.LENGTH_SHORT).show()
        } else {
            discardArmedAt = null
            back()
        }
    }
    CompanionTheme {
        val saveAction = if (destination == Destination.MODULE && dirty) {
            PageSaveAction(
                enabled =
                state.hasSelectedWatch &&
                    (state.activeAction == null || (selectedAction == state.activeAction && !draft.enabled)) &&
                    !state.busy,
                blockedReason = when {
                    !state.hasSelectedWatch -> R.string.save_blocked_no_watch
                    state.activeAction != null -> R.string.exit_to_edit
                    else -> R.string.save_blocked_busy
                },
                onSave = save@{
                    val conflict = if (draftProfile != null) {
                        draft.conflicts(
                            draftProfile.assignments.filter { it.action != selectedAction },
                            selectedAction,
                            null,
                        )
                    } else {
                        draft.conflicts(state.assignments, selectedAction, previous)
                    }
                    val error = when {
                        conflict -> R.string.assignment_conflict
                        !editor.canSave && (draft.enabled || editor.dirty) -> editor.validationError
                        else -> null
                    }
                    if (error != null) {
                        Toast.makeText(context, error, Toast.LENGTH_SHORT).show()
                        return@save
                    }
                    val replaces = draft.trigger?.takeIf { draft.mirror }?.let { trigger ->
                        buttonProfiles.flatMap { profile ->
                            profile.assignments.filter { it.trigger == trigger && it.action != selectedAction }
                                .map { profile.name to it.action }
                        }
                    }.orEmpty()
                    if (replaces.isNotEmpty() && !mirrorConfirmed) {
                        mirrorReplaces = replaces
                        return@save
                    }
                    mirrorConfirmed = false
                    val configuration = if (editor.dirty) editor.configuration else ModuleConfiguration {}
                    val trigger = draft.trigger
                    if (draftProfile != null && trigger != null) {
                        val saved = model.saveModuleInProfile(
                            draftProfile.name,
                            selectedAction,
                            trigger,
                            previous,
                            draft.enabled,
                            configuration,
                        )
                        if (saved) {
                            showSaved()
                            if (editor.dirty) editor.saved()
                            // The action now lives in a profile the pusher does not use; back to the pushers.
                            originalButton = null
                            originalGesture = null
                            draft = ModuleDraft(null, draft.gesture, draft.enabled)
                            destination = Destination.PUSHERS
                        }
                        return@save
                    }
                    val saved = model.saveModuleConfiguration(
                        selectedAction,
                        trigger,
                        previous,
                        draft.enabled,
                        configuration,
                        mirror = draft.mirror,
                    )
                    if (saved) {
                        showSaved()
                        if (editor.dirty) editor.saved()
                        originalButton = draft.button
                        originalGesture = draft.trigger?.gesture
                        draft = draft.copy(profile = null)
                    }
                },
            )
        } else if (faceEditor?.dirty == true) {
            PageSaveAction(
                enabled = state.hasSelectedWatch && state.activeAction == null && !state.busy && !faceState.busy,
                onSave = { if (faceEditor.save()) showSaved() },
                blockedReason = if (!state.hasSelectedWatch) {
                    R.string.save_blocked_no_watch
                } else {
                    R.string.save_blocked_busy
                },
            )
        } else if (pageEditor?.dirty == true) {
            PageSaveAction(
                enabled = pageEditor.canSend,
                onSave = { pageEditor.save() },
                blockedReason = when {
                    !state.hasSelectedWatch -> R.string.save_blocked_no_watch
                    state.connection != SessionState.READY -> R.string.schedule_connect
                    else -> R.string.save_blocked_busy
                },
            )
        } else {
            null
        }
        val moduleTitles by model.moduleTitles.collectAsStateWithLifecycle()
        CompositionLocalProvider(LocalModuleTitles provides moduleTitles, LocalUndo provides undo) {
            if (mirrorReplaces.isNotEmpty()) {
                val lines = mirrorReplaces.map { (profile, action) ->
                    profile + ": " + (model.modules.firstOrNull { it.action == action }?.let { moduleTitle(it) } ?: "")
                }
                AlertDialog(
                    onDismissRequest = { mirrorReplaces = emptyList() },
                    title = { Text(stringResource(R.string.mirror_replace_title)) },
                    text = { Text(lines.joinToString("\n")) },
                    confirmButton = {
                        TextButton(onClick = {
                            mirrorReplaces = emptyList()
                            mirrorConfirmed = true
                            saveAction?.onSave?.invoke()
                        }) { Text(stringResource(R.string.mirror_replace_confirm)) }
                    },
                    dismissButton = {
                        TextButton(onClick = { mirrorReplaces = emptyList() }) {
                            Text(stringResource(R.string.saved_watches_cancel))
                        }
                    },
                )
            }
            CompanionShell(saveAction = saveAction, undo = undo) { shellHeader ->
                // A message stands at the top of whatever page is open and goes once it has been seen: after
                // a tap, a while on screen, or when the page is left.
                val message = state.message
                var messageSeen by remember { mutableStateOf(false) }
                LaunchedEffect(message) {
                    messageSeen = false
                    if (message != null) {
                        messageSeen = true
                        delay(MESSAGE_MILLIS)
                        model.dismissMessage()
                    }
                }
                var messagePage by remember { mutableStateOf(destination) }
                LaunchedEffect(destination) {
                    if (messagePage != destination && messageSeen) model.dismissMessage()
                    messagePage = destination
                }
                val header: @Composable () -> Unit = {
                    shellHeader()
                    if (message != null) {
                        Text(
                            message,
                            Modifier.fillMaxWidth().clickable(onClick = model::dismissMessage)
                                .padding(horizontal = CompanionStyle.pageInset, vertical = 12.dp),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                when (destination) {
                    Destination.MENU -> MainMenu(
                        header = header,
                        onPushers = { destination = Destination.PUSHERS },
                        onNotifications = { destination = Destination.NOTIFICATIONS },
                        onSettings = { destination = Destination.SETTINGS },
                        onWatchFace = { destination = Destination.WATCH_FACE },
                        onAlarms = { destination = Destination.ALARMS },
                        onActivity = { destination = Destination.ACTIVITY },
                        watchProfile = if (watchProfiles.isEmpty()) {
                            null
                        } else {
                            {
                                WatchProfilePicker(
                                    watchProfiles.map { it.name },
                                    watchProfileInUse,
                                    state.hasSelectedWatch,
                                ) { name ->
                                    if (name == null) {
                                        model.stopWatchProfile()
                                    } else if (!model.applyWatchProfile(name)) {
                                        Toast.makeText(context, R.string.profiles_apply_failed, Toast.LENGTH_SHORT)
                                            .show()
                                    }
                                }
                            }
                        },
                        preview = {
                            val watchName = state.savedWatches.firstOrNull { it.address == model.currentAddress }?.name
                                ?.takeIf { it.isNotBlank() } ?: stringResource(R.string.watch_generic)
                            val battery = when (state.battery.level) {
                                io.github.jonassjoh.kronaby.core.protocol.BatteryLevel.NORMAL ->
                                    stringResource(R.string.watch_battery_normal)

                                io.github.jonassjoh.kronaby.core.protocol.BatteryLevel.LOW ->
                                    stringResource(R.string.watch_battery_low)

                                io.github.jonassjoh.kronaby.core.protocol.BatteryLevel.CRITICAL ->
                                    stringResource(R.string.watch_battery_critical)

                                null -> null
                            }
                            val forwarding by model.notifications.settings.collectAsStateWithLifecycle()
                            val alerts by model.phoneAlerts.settings.collectAsStateWithLifecycle()
                            // Redrawn when a pause runs out, so its line goes by itself.
                            var pauseChecked by remember { mutableStateOf(System.currentTimeMillis()) }
                            LaunchedEffect(forwarding.pausedUntil) {
                                pauseChecked = System.currentTimeMillis()
                                val left = forwarding.pausedUntil - pauseChecked
                                if (left > 0) {
                                    delay(left + PAUSE_END_MARGIN_MILLIS)
                                    pauseChecked = System.currentTimeMillis()
                                }
                            }
                            val seen = if (state.connection == SessionState.READY) {
                                state.readySince?.let {
                                    stringResource(R.string.status_connected_since, dayAndTime(context, it))
                                }
                            } else {
                                state.lastSeen?.let {
                                    stringResource(R.string.status_last_seen, dayAndTime(context, it))
                                }
                            }
                            io.github.jonassjoh.kronaby.android.ui.shell.WatchPreview(
                                faceState,
                                watchName,
                                listOfNotNull(
                                    listOfNotNull(
                                        io.github.jonassjoh.kronaby.android.ui.watch.connectionLabel(state.connection),
                                        battery?.let { stringResource(R.string.watch_battery_title) + ": " + it },
                                    ).joinToString(" · "),
                                    seen,
                                    stringResource(
                                        R.string.status_notifications_paused,
                                        clockTime(context, forwarding.pausedUntil),
                                    ).takeIf {
                                        (forwarding.enabled || forwarding.callsEnabled) &&
                                            forwarding.paused(pauseChecked)
                                    },
                                    stringResource(R.string.status_out_of_range_paused)
                                        .takeIf { alerts.phoneOutOfRange && state.phoneOutOfRangePaused },
                                ).joinToString("\n"),
                            )
                        },
                    )

                    Destination.NOTIFICATIONS -> NotificationsScreen(
                        model.notifications,
                        header,
                        // Without the background connection nothing arrives once the app leaves the screen.
                        foregroundOnly = state.backgroundSupported && state.hasRememberedWatch &&
                            !(state.backgroundEnabled && state.backgroundAssociated),
                        onBackgroundSetup = { onBackgroundChange(true) },
                    )

                    else -> key(destination) {
                        val pageKey = if (destination ==
                            Destination.MODULE
                        ) {
                            "MODULE:$selectedActionName"
                        } else {
                            destination.name
                        }
                        CompanionPage(header, pageKey) {
                            when (destination) {
                                Destination.PRIVACY -> PrivacyScreen()

                                Destination.LICENCES -> LicencesScreen {
                                    notice = it
                                    destination = Destination.NOTICE
                                }

                                Destination.NOTICE -> NoticeScreen(notice)

                                Destination.LOST_WATCH -> LostWatchScreen(
                                    model.lostWatch,
                                    model.phoneLocation::backgroundPermitted,
                                )

                                Destination.HEALTH_STEPS -> HealthStepsScreen(model)

                                Destination.PROFILES -> ProfilesScreen(model)

                                Destination.PERMISSIONS -> PermissionsScreen(state) { onBackgroundChange(true) }

                                Destination.WATCH_PROFILES -> WatchProfilesScreen(model)

                                Destination.WATCH_DETAIL -> WatchDetailScreen(
                                    model,
                                    state,
                                    watchAddress,
                                    onReconnect,
                                    onForgotten = { destination = Destination.SETTINGS },
                                )

                                Destination.WATCH_FACE -> faceEditor?.Content()

                                Destination.CALIBRATION -> CalibrationScreen(model.calibration)

                                Destination.ALARMS, Destination.GET_MOVING, Destination.ACTIVITY,
                                Destination.WATCH_QUIET_HOURS,
                                -> pageEditor?.Content()

                                Destination.PUSHERS -> {
                                    LaunchedEffect(Unit) { model.removeUnassignedCopies() }
                                    PushersScreen(
                                        state,
                                        model.modules,
                                        onAssignment = { button, gesture ->
                                            state.assignments.firstOrNull {
                                                it.trigger == ActionTrigger(button, gesture)
                                            }?.let { openModule(it.action, button, gesture) }
                                        },
                                        onModule = { action ->
                                            // The catalogue is a list of templates: every tap starts a new, empty
                                            // instance. Configured instances are reached through their pusher.
                                            model.newModuleInstance(action)?.let { openModule(it, null) }
                                        },
                                        onCopy = { action -> openModule(action, null) },
                                        profiles = buttonProfiles,
                                        activeProfiles = profilesInUse,
                                        onProfile = { name, button -> model.chooseProfile(name, button) },
                                    )
                                }

                                Destination.MODULE -> {
                                    val openTitle = moduleTitle(module)
                                    ModuleScreen(
                                        module,
                                        editor,
                                        draft,
                                        previous,
                                        state,
                                        onChange = { draft = it },
                                        onOpenMode = { destination = Destination.MODE },
                                        needsSave = dirty,
                                        onDuplicate = {
                                            model.duplicateModule(selectedAction)?.let { openModule(it, null) }
                                        },
                                        onTitle = { model.setModuleTitle(selectedAction, it) },
                                        onTest = { model.testAction(selectedAction) },
                                        taken = (draftProfile?.assignments ?: state.assignments)
                                            .filter { it.action != selectedAction }
                                            .mapNotNull { assignment ->
                                                model.modules.firstOrNull { it.action == assignment.action }
                                                    ?.let { assignment.trigger to moduleTitle(it) }
                                            }.toMap(),
                                        profiles = buttonProfiles.map { it.name },
                                        inUse = { profilesInUse.of(it) },
                                        onRemove = {
                                            val restore = model.removeModuleWithUndo(selectedAction, previous)
                                            if (restore != null) {
                                                undo.offer(resources.getString(R.string.undo_removed, openTitle)) {
                                                    if (!restore()) {
                                                        Toast.makeText(
                                                            context,
                                                            R.string.undo_failed,
                                                            Toast.LENGTH_SHORT,
                                                        )
                                                            .show()
                                                    }
                                                }
                                                selectedActionName = selectedAction.base.name
                                                editorGeneration++
                                                destination = Destination.PUSHERS
                                            }
                                        },
                                    )
                                }

                                Destination.MODE -> module.Mode()

                                Destination.BUTTON_TEST -> ButtonTestScreen(model, state)

                                Destination.DIAGNOSTICS -> WatchConnectionScreen(model, state, onScan, onKnownDevices)

                                Destination.DIAGNOSTIC_DETAILS -> DiagnosticsScreen(model, state, onShare, onSave)

                                Destination.SETTINGS -> SettingsScreen(
                                    model,
                                    state,
                                    onBackgroundChange,
                                    onWatch = {
                                        watchAddress = it
                                        destination = Destination.WATCH_DETAIL
                                    },
                                    onAddWatch = { destination = Destination.DIAGNOSTICS },
                                    onDiagnostics = { destination = Destination.DIAGNOSTICS },
                                    onButtonTest = { destination = Destination.BUTTON_TEST },
                                    onDiagnosticDetails = { destination = Destination.DIAGNOSTIC_DETAILS },
                                    onGetMoving = { destination = Destination.GET_MOVING },
                                    onCalibration = { destination = Destination.CALIBRATION },
                                    onWatchQuietHours = { destination = Destination.WATCH_QUIET_HOURS },
                                    onPrivacy = {
                                        privacyOrigin = Destination.SETTINGS
                                        destination = Destination.PRIVACY
                                    },
                                    onLicences = { destination = Destination.LICENCES },
                                    onLostWatch = { destination = Destination.LOST_WATCH },
                                    onPermissions = { destination = Destination.PERMISSIONS },
                                    onProfiles = { destination = Destination.PROFILES },
                                    onWatchProfiles = { destination = Destination.WATCH_PROFILES },
                                    onHealth = { destination = Destination.HEALTH_STEPS },
                                )

                                else -> Unit
                            }
                        }
                    }
                }
            }
        }
    }
}

private const val MESSAGE_MILLIS = 15_000L
private const val PAUSE_END_MARGIN_MILLIS = 500L
