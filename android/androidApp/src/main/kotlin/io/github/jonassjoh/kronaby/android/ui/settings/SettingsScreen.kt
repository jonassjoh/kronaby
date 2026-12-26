package io.github.jonassjoh.kronaby.android.ui.settings

import android.app.LocaleManager
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.LocaleList
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jonassjoh.kronaby.android.BuildConfig
import io.github.jonassjoh.kronaby.android.R
import io.github.jonassjoh.kronaby.android.alerts.ChimeAlarm
import io.github.jonassjoh.kronaby.android.alerts.PhoneAlerts
import io.github.jonassjoh.kronaby.android.alerts.ReminderAlarm
import io.github.jonassjoh.kronaby.android.alerts.ReminderKind
import io.github.jonassjoh.kronaby.android.app.KronabyApplication
import io.github.jonassjoh.kronaby.android.app.LabState
import io.github.jonassjoh.kronaby.android.app.WatchRuntime
import io.github.jonassjoh.kronaby.android.automation.AutomationPreferences
import io.github.jonassjoh.kronaby.android.ha.HomeAssistantDraft
import io.github.jonassjoh.kronaby.android.permissions.BluetoothPermissions
import io.github.jonassjoh.kronaby.android.persistence.SettingsBackup
import io.github.jonassjoh.kronaby.android.persistence.WatchActionStore
import io.github.jonassjoh.kronaby.android.presentation.PresentationRemote
import io.github.jonassjoh.kronaby.android.ui.designsystem.AppDesign
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionIcon
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionRow
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionSection
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionSwitchRow
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionSymbol
import io.github.jonassjoh.kronaby.android.ui.designsystem.DesignPreference
import io.github.jonassjoh.kronaby.android.ui.designsystem.NumberStepper
import io.github.jonassjoh.kronaby.android.ui.designsystem.PageTitle
import io.github.jonassjoh.kronaby.core.connection.SessionState
import io.github.jonassjoh.kronaby.core.protocol.AlertSlots
import io.github.jonassjoh.kronaby.core.protocol.BatteryLevel
import io.github.jonassjoh.kronaby.core.schedules.TimedReminder
import kotlinx.coroutines.launch

@Composable
internal fun SettingsScreen(
    model: WatchRuntime,
    state: LabState,
    onBackgroundChange: (Boolean) -> Unit,
    onWatch: (String) -> Unit,
    onAddWatch: () -> Unit,
    onDiagnostics: () -> Unit,
    onButtonTest: () -> Unit,
    onDiagnosticDetails: () -> Unit,
    onGetMoving: () -> Unit,
    onCalibration: () -> Unit,
    onWatchQuietHours: () -> Unit,
    onPrivacy: () -> Unit,
    onLicences: () -> Unit,
    onLostWatch: () -> Unit,
    onPermissions: () -> Unit = {},
    onProfiles: () -> Unit = {},
    onWatchProfiles: () -> Unit = {},
    onHealth: () -> Unit,
) {
    val recovery by model.backgroundRecovery.state.collectAsStateWithLifecycle()
    PageTitle(stringResource(R.string.section_settings))
    SavedWatchesSection(model, onWatch, onAddWatch)
    CompanionSection(stringResource(R.string.section_features)) {
        CompanionRow(stringResource(R.string.watch_profiles_title), onClick = onWatchProfiles, trailing = {
            CompanionIcon(CompanionSymbol.CHEVRON)
        })
        CompanionRow(stringResource(R.string.profiles_title), onClick = onProfiles, trailing = {
            CompanionIcon(CompanionSymbol.CHEVRON)
        })
        CompanionRow(stringResource(R.string.lost_watch_title), onClick = onLostWatch, trailing = {
            CompanionIcon(CompanionSymbol.CHEVRON)
        })
        CompanionRow(stringResource(R.string.health_title), onClick = onHealth, trailing = {
            CompanionIcon(CompanionSymbol.CHEVRON)
        })
        CompanionRow(stringResource(R.string.moving_heading), onClick = onGetMoving, trailing = {
            CompanionIcon(CompanionSymbol.CHEVRON)
        })
        // Hidden once a connected watch has shown it lacks the dnd command.
        val schedules by model.schedules.state.collectAsStateWithLifecycle()
        if (state.connection != SessionState.READY || schedules.canSetQuietHours) {
            CompanionRow(stringResource(R.string.watch_quiet_title), onClick = onWatchQuietHours, trailing = {
                CompanionIcon(CompanionSymbol.CHEVRON)
            })
        }
    }
    model.modules.forEach { it.Recovery() }
    CompanionSection(stringResource(R.string.background_heading)) {
        CompanionSwitchRow(
            stringResource(R.string.background_title),
            stringResource(R.string.background_description),
            checked = state.backgroundEnabled,
            enabled = state.backgroundSupported && state.hasRememberedWatch && !state.busy,
            onChange = onBackgroundChange,
        )
        val explanation = when {
            !state.backgroundSupported -> R.string.background_unsupported

            !state.hasRememberedWatch -> R.string.background_connect_first

            state.backgroundEnabled && !state.reconnectOnOpen -> R.string.background_paused

            state.backgroundEnabled && state.backgroundAssociated && !state.backgroundObserving ->
                R.string.background_restore_needed

            recovery.exhausted -> R.string.background_retries_exhausted

            state.backgroundReady -> null

            // Android binds the companion service (which keeps this app awake in the background) only when the
            // watch connects or appears. Approving while the official app holds the link means no such event yet.
            state.backgroundEnabled && state.backgroundAssociated &&
                state.connection != SessionState.DISCONNECTED -> R.string.background_starts_on_reconnect

            state.backgroundEnabled && state.backgroundAssociated -> R.string.background_waiting

            else -> null
        }
        explanation?.let { Text(stringResource(it), style = MaterialTheme.typography.bodySmall) }
        if (state.backgroundEnabled && !state.backgroundAssociated) {
            val setupHint = if (state.companionOffered) {
                R.string.background_setup_declined
            } else {
                R.string.background_setup_description
            }
            CompanionRow(
                stringResource(R.string.background_setup),
                subtitle = stringResource(setupHint),
                onClick = { onBackgroundChange(true) },
                trailing = { CompanionIcon(CompanionSymbol.CHEVRON_DOWN) },
            )
        }
        if (state.backgroundEnabled && state.backgroundAssociated && !state.backgroundObserving) {
            CompanionRow(stringResource(R.string.background_restore), onClick = { onBackgroundChange(true) })
        }
        if (explanation == R.string.background_starts_on_reconnect) BluetoothSettingsRow()
    }
    DesignSection()
    LanguageSection()
    VibrationSection(model)
    PhoneAlertsSection(model)
    RemindersSection(model)
    PresentationSection()
    HomeAssistantSection()
    AutomationSection()
    BackupSection()
    CopySettingsSection(model)
    CompanionSection(stringResource(R.string.settings_tools)) {
        CompanionRow(
            stringResource(R.string.diagnostics),
            onClick = onDiagnostics,
            trailing = { CompanionIcon(CompanionSymbol.CHEVRON) },
        )
        CompanionRow(
            stringResource(R.string.calibration_title),
            onClick = onCalibration,
            trailing = { CompanionIcon(CompanionSymbol.CHEVRON) },
        )
        CompanionRow(
            stringResource(R.string.button_test),
            onClick = onButtonTest,
            trailing = { CompanionIcon(CompanionSymbol.CHEVRON) },
        )
        CompanionRow(
            stringResource(R.string.permissions_title),
            onClick = onPermissions,
            trailing = { CompanionIcon(CompanionSymbol.CHEVRON) },
        )
        CompanionRow(
            stringResource(R.string.diagnostics_title),
            onClick = onDiagnosticDetails,
            trailing = { CompanionIcon(CompanionSymbol.CHEVRON) },
        )
    }
    CompanionSection(stringResource(R.string.about_heading)) {
        CompanionRow(
            stringResource(R.string.app_name),
            subtitle = stringResource(R.string.app_version, BuildConfig.VERSION_NAME),
        )
        CompanionRow(stringResource(R.string.privacy_title), onClick = onPrivacy, trailing = {
            CompanionIcon(CompanionSymbol.CHEVRON)
        })
        CompanionRow(stringResource(R.string.notices_title), onClick = onLicences, trailing = {
            CompanionIcon(CompanionSymbol.CHEVRON)
        })
        SourceCodeRow()
    }
}

@Composable
private fun AutomationSection() {
    val context = LocalContext.current
    val preferences = remember { AutomationPreferences(context) }
    var enabled by remember { mutableStateOf(preferences.enabled) }
    var token by remember { mutableStateOf(preferences.token) }
    val tokenLabel = stringResource(R.string.automation_token)
    CompanionSection(stringResource(R.string.automation_heading)) {
        CompanionSwitchRow(
            stringResource(R.string.automation_enabled),
            stringResource(R.string.automation_enabled_description),
            enabled,
        ) {
            preferences.setEnabled(it)
            enabled = it
        }
        if (enabled) {
            CompanionRow(stringResource(R.string.automation_token), subtitle = token)
            CompanionRow(stringResource(R.string.automation_token_copy), onClick = {
                context.getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText(tokenLabel, token))
                Toast.makeText(context, R.string.automation_token_copied, Toast.LENGTH_SHORT).show()
            })
            CompanionRow(
                stringResource(R.string.automation_token_new),
                subtitle = stringResource(R.string.automation_token_new_description),
                onClick = { token = preferences.regenerate() },
            )
        }
    }
}

/**
 * Every saved watch across all watch slots (watches connected at the same time). The check marks the watch the
 * home screen shows. Empty slots are never listed; "Add watch" fills one, or adds a slot so the new watch connects
 * alongside the others. A watch is removed with Forget on its detail page.
 */
@Composable
private fun SavedWatchesSection(current: WatchRuntime, onWatch: (String) -> Unit, onAddWatch: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as KronabyApplication
    fun show(slot: Int) {
        app.selectSlot(slot)
        (context as? android.app.Activity)?.recreate()
    }
    CompanionSection(stringResource(R.string.saved_watches_title)) {
        app.runtimes.forEach { runtime ->
            val slotState by runtime.state.collectAsStateWithLifecycle()
            slotState.savedWatches.forEach { watch ->
                val shown = runtime === current && slotState.selectedWatchAddress == watch.address
                CompanionRow(
                    savedWatchName(watch),
                    subtitle = savedWatchStatus(watch, slotState),
                    onClick = {
                        // The page survives the recreation that switches to the watch's slot.
                        onWatch(watch.address)
                        if (runtime !== current) show(runtime.slot)
                    },
                    trailing = {
                        if (shown) CompanionIcon(CompanionSymbol.CHECK)
                        CompanionIcon(CompanionSymbol.CHEVRON)
                    },
                )
            }
        }
        CompanionRow(
            stringResource(R.string.add_watch),
            onClick = {
                // The first watch goes into the original slot; later ones get a slot of their own.
                val slot = app.runtimes.firstOrNull { it.state.value.savedWatches.isEmpty() }?.slot ?: app.addSlot()
                onAddWatch()
                if (slot != current.slot) show(slot)
            },
            trailing = { CompanionIcon(CompanionSymbol.PLUS) },
        )
    }
}

@Composable
private fun HomeAssistantSection() {
    val context = LocalContext.current
    val ha = remember { io.github.jonassjoh.kronaby.android.ha.HomeAssistant(context) }
    var storedUrl by remember { mutableStateOf(ha.url) }
    var storedToken by remember { mutableStateOf(ha.token) }
    // What is typed survives a rotation and leaving the page. Null = as stored, so a stored token is not copied here.
    var typedUrl by rememberSaveable { mutableStateOf(HomeAssistantDraft.url) }
    var typedToken by rememberSaveable { mutableStateOf(HomeAssistantDraft.token) }
    SideEffect {
        HomeAssistantDraft.url = typedUrl
        HomeAssistantDraft.token = typedToken
    }
    val unsaved = typedUrl != null || typedToken != null
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    CompanionSection(stringResource(R.string.ha_heading)) {
        androidx.compose.material3.OutlinedTextField(
            value = typedUrl ?: storedUrl,
            onValueChange = { typed -> typedUrl = typed.take(200).takeIf { it != storedUrl } },
            label = { Text(stringResource(R.string.ha_url)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        androidx.compose.material3.OutlinedTextField(
            value = typedToken ?: storedToken,
            onValueChange = { typed -> typedToken = typed.take(400).takeIf { it != storedToken } },
            label = { Text(stringResource(R.string.ha_token)) },
            singleLine = true,
            visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
        )
        val unsavedHint = if (unsaved) stringResource(R.string.ha_unsaved) else null
        CompanionRow(stringResource(R.string.ha_save_test), subtitle = unsavedHint, onClick = {
            ha.save(typedUrl ?: storedUrl, typedToken ?: storedToken)
            storedUrl = ha.url
            storedToken = ha.token
            typedUrl = null
            typedToken = null
            scope.launch {
                val ok = ha.test()
                Toast.makeText(context, if (ok) R.string.ha_test_ok else R.string.ha_test_failed, Toast.LENGTH_LONG)
                    .show()
            }
        })
        Text(stringResource(R.string.ha_guide), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun PresentationSection() {
    val context = LocalContext.current
    val remote = remember { PresentationRemote.get(context) }
    val state by remote.state.collectAsStateWithLifecycle()
    var showHosts by remember { mutableStateOf(false) }
    // A permission refused in the dialog is reported by start() itself.
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        remote.start()
    }
    LaunchedEffect(state.message) {
        state.message?.let {
            Toast.makeText(context, it, Toast.LENGTH_LONG).show()
            remote.clearMessage()
        }
    }
    CompanionSection(stringResource(R.string.presentation_heading)) {
        if (!state.supported) {
            Text(stringResource(R.string.presentation_unsupported))
            return@CompanionSection
        }
        CompanionSwitchRow(
            stringResource(R.string.presentation_enable),
            stringResource(R.string.presentation_enable_description),
            state.registered,
        ) {
            when {
                !it -> remote.stop()
                BluetoothPermissions.canConnect(context) -> remote.start()
                else -> permission.launch(BluetoothPermissions.connectPermissions())
            }
        }
        if (state.registered) {
            Text(
                if (state.connected) {
                    stringResource(R.string.presentation_connected, state.host.orEmpty())
                } else {
                    stringResource(R.string.presentation_waiting)
                },
            )
            CompanionRow(stringResource(R.string.presentation_discoverable), onClick = {
                runCatching {
                    context.startActivity(
                        Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE)
                            .putExtra(android.bluetooth.BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 120),
                    )
                }
            })
            CompanionRow(stringResource(R.string.presentation_connect), onClick = { showHosts = !showHosts })
            if (showHosts) {
                remote.pairedHosts().forEach { device ->
                    @android.annotation.SuppressLint("MissingPermission")
                    val name = runCatching { device.name }.getOrNull() ?: device.address
                    CompanionRow(name, onClick = {
                        if (!remote.connect(device)) {
                            Toast.makeText(context, R.string.presentation_connect_failed, Toast.LENGTH_SHORT).show()
                        }
                        showHosts = false
                    })
                }
            }
        }
    }
}

@Composable
private fun PhoneAlertsSection(model: WatchRuntime) {
    val alerts by model.phoneAlerts.settings.collectAsStateWithLifecycle()
    val state by model.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // The left-behind alert is a notification. Whether Android shows any is read again when the permission dialog
    // closes and when the app comes back from Android's settings.
    var canNotify by remember { mutableStateOf(notificationsEnabled(context)) }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        canNotify = notificationsEnabled(context)
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) canNotify = notificationsEnabled(context)
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    CompanionSection(stringResource(R.string.alerts_heading)) {
        CompanionSwitchRow(
            stringResource(R.string.alerts_left_behind),
            stringResource(R.string.alerts_left_behind_description),
            alerts.leftBehind,
        ) {
            if (it && android.os.Build.VERSION.SDK_INT >= 33) {
                notifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            }
            model.phoneAlerts.configure(alerts.copy(leftBehind = it))
        }
        if (alerts.leftBehind && !canNotify) {
            CompanionRow(
                stringResource(R.string.alerts_left_behind_allow),
                subtitle = stringResource(R.string.alerts_left_behind_allow_description),
                onClick = {
                    try {
                        context.startActivity(
                            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                        )
                    } catch (_: ActivityNotFoundException) {
                        Toast.makeText(context, R.string.permission_screen_unavailable, Toast.LENGTH_SHORT).show()
                    }
                },
                trailing = { CompanionIcon(CompanionSymbol.CHEVRON) },
            )
        }
        // Known only while a watch is ready; a switch left on stays editable so it can be turned off.
        val outOfRangeUnsupported = state.phoneOutOfRangeSupported == false
        CompanionSwitchRow(
            stringResource(R.string.alerts_phone_out_of_range),
            stringResource(
                when {
                    outOfRangeUnsupported -> R.string.alerts_phone_out_of_range_unsupported
                    alerts.phoneOutOfRange && state.phoneOutOfRangePaused -> R.string.alerts_phone_out_of_range_paused
                    else -> R.string.alerts_phone_out_of_range_description
                },
            ),
            alerts.phoneOutOfRange,
            enabled = !outOfRangeUnsupported || alerts.phoneOutOfRange,
        ) { model.phoneAlerts.configure(alerts.copy(phoneOutOfRange = it)) }
        if (alerts.phoneOutOfRange) {
            NumberStepper(
                stringResource(R.string.alerts_slot),
                alerts.alertSlots.phoneOutOfRange,
                AlertSlots.RANGE,
            ) { model.phoneAlerts.configure(alerts.copy(alertSlots = alerts.alertSlots.copy(phoneOutOfRange = it))) }
        }
        CompanionSwitchRow(
            stringResource(R.string.alerts_watch_battery),
            stringResource(R.string.alerts_watch_battery_description),
            alerts.watchBattery,
        ) { model.phoneAlerts.configure(alerts.copy(watchBattery = it)) }
        if (alerts.watchBattery) {
            NumberStepper(
                stringResource(R.string.reminders_pulses),
                alerts.watchBatteryPulses,
                PhoneAlerts.PULSES,
            ) { model.phoneAlerts.configure(alerts.copy(watchBatteryPulses = it)) }
            NumberStepper(
                stringResource(R.string.notification_hour_hand),
                alerts.watchBatteryHourHand,
                PhoneAlerts.HANDS,
            ) { model.phoneAlerts.configure(alerts.copy(watchBatteryHourHand = it)) }
            NumberStepper(
                stringResource(R.string.notification_minute_hand),
                alerts.watchBatteryMinuteHand,
                PhoneAlerts.HANDS,
            ) { model.phoneAlerts.configure(alerts.copy(watchBatteryMinuteHand = it)) }
        }
        CompanionSwitchRow(
            stringResource(R.string.alerts_chime),
            stringResource(R.string.alerts_chime_description),
            alerts.hourlyChime,
        ) { model.phoneAlerts.configure(alerts.copy(hourlyChime = it)) }
        if (alerts.hourlyChime) {
            CompanionSwitchRow(
                stringResource(R.string.alerts_chime_morse),
                stringResource(R.string.alerts_chime_morse_description),
                alerts.chimeMorse,
            ) { model.phoneAlerts.configure(alerts.copy(chimeMorse = it)) }
            NumberStepper(
                stringResource(R.string.notification_hour_hand),
                alerts.chimeHourHand,
                PhoneAlerts.HANDS,
            ) { model.phoneAlerts.configure(alerts.copy(chimeHourHand = it)) }
            NumberStepper(
                stringResource(R.string.notification_minute_hand),
                alerts.chimeMinuteHand,
                PhoneAlerts.HANDS,
            ) { model.phoneAlerts.configure(alerts.copy(chimeMinuteHand = it)) }
        }
        val reminders by model.reminders.settings.collectAsStateWithLifecycle()
        ChimeConsentRow(model, alerts.hourlyChime || reminders.values.any { it.enabled })
        CompanionSwitchRow(
            stringResource(R.string.alerts_low_battery),
            "",
            alerts.lowBattery,
        ) { model.phoneAlerts.configure(alerts.copy(lowBattery = it)) }
        if (alerts.lowBattery) {
            NumberStepper(
                stringResource(R.string.alerts_low_battery_threshold),
                alerts.batteryThreshold,
                PhoneAlerts.THRESHOLDS,
                step = 5,
            ) { model.phoneAlerts.configure(alerts.copy(batteryThreshold = it)) }
            NumberStepper(
                stringResource(R.string.notification_hour_hand),
                alerts.lowBatteryHourHand,
                PhoneAlerts.HANDS,
            ) { model.phoneAlerts.configure(alerts.copy(lowBatteryHourHand = it)) }
            NumberStepper(
                stringResource(R.string.notification_minute_hand),
                alerts.lowBatteryMinuteHand,
                PhoneAlerts.HANDS,
            ) { model.phoneAlerts.configure(alerts.copy(lowBatteryMinuteHand = it)) }
            Text(
                stringResource(R.string.alerts_low_battery_explained, alerts.batteryThreshold),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
    CompanionSection(stringResource(R.string.alerts_own_heading)) {
        val slots = alerts.alertSlots
        Text(stringResource(R.string.alerts_own_guide), style = MaterialTheme.typography.bodySmall)
        NumberStepper(
            stringResource(R.string.alerts_own_get_moving),
            slots.getMoving,
            AlertSlots.RANGE,
        ) { model.phoneAlerts.configure(alerts.copy(alertSlots = slots.copy(getMoving = it))) }
        NumberStepper(
            stringResource(R.string.alerts_own_step_goal),
            slots.stepGoal,
            AlertSlots.RANGE,
        ) { model.phoneAlerts.configure(alerts.copy(alertSlots = slots.copy(stepGoal = it))) }
        NumberStepper(
            stringResource(R.string.alerts_own_alarm),
            slots.alarm,
            AlertSlots.RANGE,
        ) { model.phoneAlerts.configure(alerts.copy(alertSlots = slots.copy(alarm = it))) }
    }
}

private fun notificationsEnabled(context: Context): Boolean =
    context.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() == true

@Composable
private fun RemindersSection(model: WatchRuntime) {
    val all by model.reminders.settings.collectAsStateWithLifecycle()
    CompanionSection(stringResource(R.string.reminders_heading)) {
        ReminderKind.entries.forEach { kind ->
            val reminder = all.getValue(kind)
            fun save(value: TimedReminder) = model.reminders.configure(kind, value)
            CompanionSwitchRow(
                stringResource(if (kind == ReminderKind.DRINK) R.string.reminders_drink else R.string.reminders_move),
                stringResource(
                    if (kind == ReminderKind.DRINK) {
                        R.string.reminders_drink_description
                    } else {
                        R.string.reminders_move_description
                    },
                ),
                reminder.enabled,
            ) { save(reminder.copy(enabled = it)) }
            if (reminder.enabled) {
                NumberStepper(
                    stringResource(R.string.reminders_interval),
                    reminder.intervalMinutes,
                    TimedReminder.INTERVAL_MINUTES,
                    step = TimedReminder.INTERVAL_STEP,
                ) {
                    save(
                        reminder.copy(
                            intervalMinutes = it,
                            offsetMinutes = reminder.offsetMinutes.coerceAtMost(it - TimedReminder.OFFSET_STEP),
                        ),
                    )
                }
                NumberStepper(
                    stringResource(R.string.reminders_offset),
                    reminder.offsetMinutes,
                    0..minOf(TimedReminder.OFFSET_MINUTES.last, reminder.intervalMinutes - TimedReminder.OFFSET_STEP),
                    step = TimedReminder.OFFSET_STEP,
                    description = stringResource(R.string.reminders_offset_description),
                ) { save(reminder.copy(offsetMinutes = it)) }
                NumberStepper(stringResource(R.string.reminders_from), reminder.fromHour, 0..23) {
                    save(reminder.copy(fromHour = it.coerceAtMost(reminder.toHour - 1)))
                }
                NumberStepper(stringResource(R.string.reminders_to), reminder.toHour, 1..24) {
                    save(reminder.copy(toHour = it.coerceAtLeast(reminder.fromHour + 1)))
                }
                NumberStepper(stringResource(R.string.reminders_pulses), reminder.pulses, TimedReminder.PULSES) {
                    save(reminder.copy(pulses = it))
                }
                NumberStepper(stringResource(R.string.notification_hour_hand), reminder.hourHand, TimedReminder.HAND) {
                    save(reminder.copy(hourHand = it))
                }
                NumberStepper(
                    stringResource(R.string.notification_minute_hand),
                    reminder.minuteHand,
                    TimedReminder.HAND,
                ) { save(reminder.copy(minuteHand = it)) }
            }
        }
        Text(stringResource(R.string.reminders_guide), style = MaterialTheme.typography.bodySmall)
    }
}

/** Takes over the settings of another saved watch for the watch shown, after a confirmation; then restarts. */
@Composable
private fun CopySettingsSection(model: WatchRuntime) {
    val context = LocalContext.current
    val app = context.applicationContext as KronabyApplication
    val target = model.currentAddress ?: return
    val others = app.runtimes.flatMap { it.state.collectAsStateWithLifecycle().value.savedWatches }
        .filterNot { it.address.equals(target, ignoreCase = true) }
    if (others.isEmpty()) return
    var source by remember { mutableStateOf<String?>(null) }
    CompanionSection(stringResource(R.string.copy_settings_heading)) {
        others.forEach { watch ->
            CompanionRow(
                stringResource(R.string.copy_settings_from, savedWatchName(watch)),
                onClick = { source = watch.address },
            )
        }
        Text(stringResource(R.string.copy_settings_guide), style = MaterialTheme.typography.bodySmall)
    }
    val from = source ?: return
    AlertDialog(
        onDismissRequest = { source = null },
        title = { Text(stringResource(R.string.copy_settings_heading)) },
        text = { Text(stringResource(R.string.copy_settings_confirm)) },
        dismissButton = {
            TextButton(onClick = { source = null }) {
                Text(stringResource(android.R.string.cancel))
            }
        },
        confirmButton = {
            TextButton(onClick = {
                source = null
                if (!WatchActionStore.copy(context, from, target)) {
                    Toast.makeText(context, R.string.copy_settings_failed, Toast.LENGTH_LONG).show()
                    return@TextButton
                }
                Toast.makeText(context, R.string.copy_settings_done, Toast.LENGTH_LONG).show()
                // Every controller loaded its settings at start-up; restart the app so they read the copied ones.
                context.packageManager.getLaunchIntentForPackage(context.packageName)?.let { launch ->
                    context.startActivity(Intent.makeRestartActivityTask(launch.component))
                }
                Runtime.getRuntime().exit(0)
            }) { Text(stringResource(R.string.copy_settings_action)) }
        },
    )
}

@Composable
private fun VibrationSection(model: WatchRuntime) {
    val stronger by model.strongerVibrations.collectAsStateWithLifecycle()
    CompanionSection(stringResource(R.string.vibration_heading)) {
        CompanionSwitchRow(
            stringResource(R.string.vibration_stronger),
            stringResource(R.string.vibration_stronger_description),
            stronger,
        ) { model.setStrongerVibrations(it) }
    }
}

@Composable
private fun BackupSection() {
    val context = LocalContext.current
    val exporter =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            val ok = runCatching {
                context.contentResolver.openOutputStream(uri, "wt").use { out ->
                    checkNotNull(out).write(SettingsBackup.export(context).toByteArray())
                }
            }.isSuccess
            Toast.makeText(
                context,
                if (ok) R.string.backup_exported else R.string.backup_failed,
                Toast.LENGTH_LONG,
            ).show()
        }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val imported = runCatching {
            val text = context.contentResolver.openInputStream(uri).use {
                checkNotNull(it).readBytes().decodeToString()
            }
            SettingsBackup.import(context, text)
        }.getOrNull()
        if (imported == null) {
            Toast.makeText(context, R.string.backup_invalid, Toast.LENGTH_LONG).show()
            return@rememberLauncherForActivityResult
        }
        Toast.makeText(
            context,
            if (imported.automationHeldOff) R.string.backup_imported_automation_off else R.string.backup_imported,
            Toast.LENGTH_LONG,
        ).show()
        // Every controller loaded its settings at start-up; restart the app so they all read the imported ones.
        context.packageManager.getLaunchIntentForPackage(context.packageName)?.let { launch ->
            context.startActivity(Intent.makeRestartActivityTask(launch.component))
        }
        Runtime.getRuntime().exit(0)
    }
    CompanionSection(stringResource(R.string.backup_heading)) {
        CompanionRow(
            stringResource(R.string.backup_export),
            subtitle = stringResource(R.string.backup_export_description),
            onClick = { exporter.launch("kronaby-unofficial-settings.json") },
        )
        CompanionRow(
            stringResource(R.string.backup_import),
            subtitle = stringResource(R.string.backup_import_description),
            onClick = { importer.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) },
        )
    }
}

@Composable
private fun DesignSection() {
    val context = LocalContext.current
    val current = DesignPreference.current
    CompanionSection(stringResource(R.string.design_heading)) {
        AppDesign.entries.forEach { design ->
            val label = stringResource(
                when (design) {
                    AppDesign.AMOLED -> R.string.design_amoled
                    AppDesign.ORIGINAL -> R.string.design_original
                    AppDesign.WHITE -> R.string.design_white
                },
            )
            CompanionRow(
                label,
                modifier = Modifier.semantics { selected = design == current },
                onClick = { DesignPreference.set(context, design) },
                trailing = { if (design == current) CompanionIcon(CompanionSymbol.CHECK) },
            )
        }
    }
}

/** Endonyms, so each language is recognisable whatever the current one is. Empty tag = follow the phone. */
private val APP_LANGUAGES = listOf("" to null, "en" to "English", "de" to "Deutsch", "sv" to "Svenska")

/** Per-app language through Android 13+'s LocaleManager; older Android versions follow the phone's language. */
@Composable
private fun LanguageSection() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val context = LocalContext.current
    val manager = context.getSystemService(LocaleManager::class.java) ?: return
    val current = manager.applicationLocales.get(0)?.language.orEmpty()
    CompanionSection(stringResource(R.string.language_heading)) {
        APP_LANGUAGES.forEach { (tag, name) ->
            CompanionRow(
                name ?: stringResource(R.string.language_phone),
                modifier = Modifier.semantics { selected = tag == current },
                onClick = { manager.applicationLocales = LocaleList.forLanguageTags(tag) },
                trailing = { if (tag == current) CompanionIcon(CompanionSymbol.CHECK) },
            )
        }
    }
}

@Composable
private fun SourceCodeRow() {
    val context = LocalContext.current
    CompanionRow(
        stringResource(R.string.source_code_title),
        onClick = {
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(SOURCE_CODE_URL)))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(context, R.string.source_code_open_failed, Toast.LENGTH_SHORT).show()
            }
        },
        trailing = { CompanionIcon(CompanionSymbol.CHEVRON) },
    )
}

@Composable
private fun BluetoothSettingsRow() {
    val context = LocalContext.current
    CompanionRow(
        stringResource(R.string.bluetooth_settings),
        onClick = {
            try {
                context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(context, R.string.bluetooth_settings_unavailable, Toast.LENGTH_SHORT).show()
            }
        },
        trailing = { CompanionIcon(CompanionSymbol.CHEVRON) },
    )
}

private const val SOURCE_CODE_URL = "https://github.com/jonassjoh/kronaby"

/** The chime and the reminders are on time while the phone sleeps only with Android's "Alarms & reminders" consent. */
@Composable
private fun ChimeConsentRow(model: WatchRuntime, chime: Boolean) {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(ChimeAlarm.exactAllowed(context)) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        // Coming back from Android's settings: read the consent again and arm the alarm.
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                allowed = ChimeAlarm.exactAllowed(context)
                model.phoneAlerts.refreshChime()
                ReminderAlarm.schedule(context)
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    if (!chime || allowed || Build.VERSION.SDK_INT < 31) return
    CompanionRow(
        stringResource(R.string.alerts_chime_exact),
        subtitle = stringResource(R.string.alerts_chime_exact_description),
        onClick = {
            try {
                context.startActivity(
                    Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${context.packageName}")),
                )
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(context, R.string.alerts_chime_exact_unavailable, Toast.LENGTH_SHORT).show()
            }
        },
        trailing = { CompanionIcon(CompanionSymbol.CHEVRON) },
    )
}
