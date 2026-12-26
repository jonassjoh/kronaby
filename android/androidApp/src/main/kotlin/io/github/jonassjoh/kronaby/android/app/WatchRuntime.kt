package io.github.jonassjoh.kronaby.android.app

import android.annotation.SuppressLint
import android.app.Application
import android.app.KeyguardManager
import android.app.NotificationManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.companion.AssociationRequest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import io.github.jonassjoh.kronaby.android.BuildConfig
import io.github.jonassjoh.kronaby.android.R
import io.github.jonassjoh.kronaby.android.activity.ActivityController
import io.github.jonassjoh.kronaby.android.alarm.PhoneAlarm
import io.github.jonassjoh.kronaby.android.alarm.WakeAlarm
import io.github.jonassjoh.kronaby.android.alerts.AlertWakeLock
import io.github.jonassjoh.kronaby.android.alerts.PhoneAlerts
import io.github.jonassjoh.kronaby.android.alerts.ReminderAlarm
import io.github.jonassjoh.kronaby.android.alerts.ReminderKind
import io.github.jonassjoh.kronaby.android.alerts.Reminders
import io.github.jonassjoh.kronaby.android.bluetooth.AndroidWatchTransport
import io.github.jonassjoh.kronaby.android.bluetooth.BackgroundPreferences
import io.github.jonassjoh.kronaby.android.bluetooth.BackgroundReconnectController
import io.github.jonassjoh.kronaby.android.bluetooth.BackgroundRecoveryConditions
import io.github.jonassjoh.kronaby.android.bluetooth.CompanionBackgroundPolicy
import io.github.jonassjoh.kronaby.android.bluetooth.CompanionWatchManager
import io.github.jonassjoh.kronaby.android.bluetooth.DeviceListing
import io.github.jonassjoh.kronaby.android.bluetooth.ForegroundReconnectPolicy
import io.github.jonassjoh.kronaby.android.bluetooth.PresenceSignal
import io.github.jonassjoh.kronaby.android.bluetooth.WatchDiscovery
import io.github.jonassjoh.kronaby.android.bluetooth.mergeDeviceListings
import io.github.jonassjoh.kronaby.android.calibration.CalibrationController
import io.github.jonassjoh.kronaby.android.diagnostics.BatteryHistory
import io.github.jonassjoh.kronaby.android.diagnostics.DiagnosticLog
import io.github.jonassjoh.kronaby.android.diagnostics.DiagnosticLogSettings
import io.github.jonassjoh.kronaby.android.diagnostics.DiagnosticLogSettingsStore
import io.github.jonassjoh.kronaby.android.diagnostics.LinkEvent
import io.github.jonassjoh.kronaby.android.diagnostics.LinkHistory
import io.github.jonassjoh.kronaby.android.diagnostics.WatchHistoryStore
import io.github.jonassjoh.kronaby.android.diagnostics.writeDiagnosticText
import io.github.jonassjoh.kronaby.android.dial.DialClock
import io.github.jonassjoh.kronaby.android.dial.DialController
import io.github.jonassjoh.kronaby.android.health.AndroidHealthSteps
import io.github.jonassjoh.kronaby.android.health.HealthStepsExport
import io.github.jonassjoh.kronaby.android.location.LostWatchController
import io.github.jonassjoh.kronaby.android.modules.ModuleEnvironment
import io.github.jonassjoh.kronaby.android.modules.SwitchedProfile
import io.github.jonassjoh.kronaby.android.modules.WatchModule
import io.github.jonassjoh.kronaby.android.modules.createModule
import io.github.jonassjoh.kronaby.android.modules.feedback.sendWatchFeedback
import io.github.jonassjoh.kronaby.android.modules.feedback.sendWatchPattern
import io.github.jonassjoh.kronaby.android.modules.installedModules
import io.github.jonassjoh.kronaby.android.modules.location.AndroidBookmarkLocation
import io.github.jonassjoh.kronaby.android.notifications.IncomingCall
import io.github.jonassjoh.kronaby.android.notifications.NotificationAccess
import io.github.jonassjoh.kronaby.android.notifications.NotificationRelay
import io.github.jonassjoh.kronaby.android.notifications.NotificationSettingsStore
import io.github.jonassjoh.kronaby.android.notifications.phoneIsRinging
import io.github.jonassjoh.kronaby.android.permissions.BluetoothPermissions
import io.github.jonassjoh.kronaby.android.persistence.FileWatchMetadataCache
import io.github.jonassjoh.kronaby.android.persistence.ModuleConfiguration
import io.github.jonassjoh.kronaby.android.persistence.ProfileCodec
import io.github.jonassjoh.kronaby.android.persistence.RememberedWatch
import io.github.jonassjoh.kronaby.android.persistence.RememberedWatchStore
import io.github.jonassjoh.kronaby.android.persistence.SavedWatch
import io.github.jonassjoh.kronaby.android.persistence.WatchActionStore
import io.github.jonassjoh.kronaby.android.schedules.MIRROR_ALARM_ID
import io.github.jonassjoh.kronaby.android.schedules.ManagedSchedule
import io.github.jonassjoh.kronaby.android.schedules.ScheduleController
import io.github.jonassjoh.kronaby.android.ui.diagnostics.buttonLabelRes
import io.github.jonassjoh.kronaby.android.ui.diagnostics.gestureLabelRes
import io.github.jonassjoh.kronaby.android.widget.GestureWidget
import io.github.jonassjoh.kronaby.core.actions.ActionAssignment
import io.github.jonassjoh.kronaby.core.actions.ActionTrigger
import io.github.jonassjoh.kronaby.core.actions.FeatureRegistry
import io.github.jonassjoh.kronaby.core.actions.ModuleEnablement
import io.github.jonassjoh.kronaby.core.actions.MorseTime
import io.github.jonassjoh.kronaby.core.actions.PressQueue
import io.github.jonassjoh.kronaby.core.actions.WatchAction
import io.github.jonassjoh.kronaby.core.actions.assignmentConflict
import io.github.jonassjoh.kronaby.core.actions.updateActionAssignment
import io.github.jonassjoh.kronaby.core.automation.AutomationRequest
import io.github.jonassjoh.kronaby.core.compatibility.CompatibilityReport
import io.github.jonassjoh.kronaby.core.compatibility.DiagnosticFeature
import io.github.jonassjoh.kronaby.core.connection.ButtonExploration
import io.github.jonassjoh.kronaby.core.connection.CommandDiagnostics
import io.github.jonassjoh.kronaby.core.connection.LinkDropGuard
import io.github.jonassjoh.kronaby.core.connection.SessionState
import io.github.jonassjoh.kronaby.core.connection.WatchSession
import io.github.jonassjoh.kronaby.core.dial.DialSettings
import io.github.jonassjoh.kronaby.core.dial.HandAngles
import io.github.jonassjoh.kronaby.core.dial.clockHands
import io.github.jonassjoh.kronaby.core.notifications.HandTarget
import io.github.jonassjoh.kronaby.core.profiles.ActiveProfiles
import io.github.jonassjoh.kronaby.core.profiles.AutomaticSwitch
import io.github.jonassjoh.kronaby.core.profiles.ButtonProfile
import io.github.jonassjoh.kronaby.core.profiles.ProfileNotifications
import io.github.jonassjoh.kronaby.core.profiles.ProfilePart
import io.github.jonassjoh.kronaby.core.profiles.ProfileSelection
import io.github.jonassjoh.kronaby.core.profiles.ProfileSwitch
import io.github.jonassjoh.kronaby.core.profiles.WatchProfile
import io.github.jonassjoh.kronaby.core.protocol.WatchBattery
import io.github.jonassjoh.kronaby.core.protocol.WatchButton
import io.github.jonassjoh.kronaby.core.protocol.WatchButtonEvent
import io.github.jonassjoh.kronaby.core.protocol.WatchCommand
import io.github.jonassjoh.kronaby.core.protocol.WatchGesture
import io.github.jonassjoh.kronaby.core.protocol.WatchProtocol
import io.github.jonassjoh.kronaby.core.schedules.TimedReminder
import io.github.jonassjoh.kronaby.core.schedules.WeeklyAlarm
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime

data class LabState(
    val battery: WatchBattery = WatchBattery(),
    val reportsBatteryPercent: Boolean = false,
    val connection: SessionState = SessionState.DISCONNECTED,
    val devices: List<DeviceListing> = emptyList(),
    val scanning: Boolean = false,
    val busy: Boolean = false,
    val canVibrate: Boolean = false,
    val canStop: Boolean = false,
    val commandCount: Int = 0,
    val compatibility: CompatibilityReport? = null,
    val usedCachedCommands: Boolean = false,
    /** Whether the ready watch can vibrate by itself on connection loss; null while not ready. */
    val phoneOutOfRangeSupported: Boolean? = null,
    /** The phone-out-of-range alert is held back because the connection keeps dropping. */
    val phoneOutOfRangePaused: Boolean = false,
    val exporting: Boolean = false,
    val exportMessage: String? = null,
    val message: String? = null,
    val buttonExploration: ButtonExploration = ButtonExploration(),
    val assignments: List<ActionAssignment> = emptyList(),
    val hasSelectedWatch: Boolean = false,
    val activeAction: WatchAction? = null,
    val moduleEnablement: ModuleEnablement = ModuleEnablement(),
    val hasRememberedWatch: Boolean = false,
    val reconnectOnOpen: Boolean = false,
    val backgroundSupported: Boolean = false,
    val backgroundEnabled: Boolean = false,
    val backgroundAssociated: Boolean = false,
    val backgroundReady: Boolean = false,
    val backgroundObserving: Boolean = false,
    val companionOffered: Boolean = false,
    val savedWatches: List<SavedWatch> = emptyList(),
    val selectedWatchAddress: String? = null,
    // Wall-clock times: since when the watch is ready, and when it last was (also while it is).
    val readySince: Long? = null,
    val lastSeen: Long? = null,
)

/**
 * One runtime per watch slot. Slot 0 is the original single-watch runtime; further slots let several watches
 * be connected at the same time, each with its own connection, buttons, dials and titles.
 */
@SuppressLint("MissingPermission")
class WatchRuntime(
    application: Application,
    val slot: Int = 0,
    private val addressInUseElsewhere: (String) -> Boolean = { false },
    private val moved: () -> Unit = {},
    private val alarmWanted: () -> Boolean = { true },
    private val notificationsWanted: () -> Boolean = { true },
    private val otherRuntimes: () -> List<WatchRuntime> = { emptyList() },
) {
    private val context = application
    private val runtimeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val adapter get() = context.getSystemService(BluetoothManager::class.java)?.adapter
    private val mutableState = MutableStateFlow(LabState())
    val state = mutableState.asStateFlow()

    // The log is kept apart from the UI state: a log line must not make every screen that shows the watch redraw.
    // Declared before init, which already logs.
    private val diagnosticLog = DiagnosticLog(
        DiagnosticLog.slotFile(application.filesDir, slot),
        { DiagnosticLogSettingsStore.settings(application).value },
    )

    /** How long the log is kept and whether it holds the traffic with the watch; shared by all watch slots. */
    val logSettings = DiagnosticLogSettingsStore.settings(application)
    private val mutableLogRevision = MutableStateFlow(0)

    /** Changes with every log line; the lines are read with [logSnapshot] only where they are shown or exported. */
    val logRevision = mutableLogRevision.asStateFlow()
    private val devices = mutableMapOf<String, BluetoothDevice>()
    private val history = WatchHistoryStore(application)
    private val mutableBatteryHistory = MutableStateFlow(BatteryHistory())

    /** Battery readings of the shown watch and the day its battery was replaced. */
    val batteryHistory = mutableBatteryHistory.asStateFlow()
    private val mutableLinkHistory = MutableStateFlow(LinkHistory())

    /** Connections and losses of the shown watch over the last days. */
    val linkHistory = mutableLinkHistory.asStateFlow()
    private var session: WatchSession? = null
    private var lastSteps: Long? = null
    private var lastStepRiseAt = 0L
    private var alarmMuteJob: Job? = null

    // Until when (elapsed realtime) the alarm's slot is left out of every alert_assign write; 0 while it is not muted.
    private var alarmMutedUntil = 0L
    private var features: FeatureRegistry? = null
    private var actionJob: Job? = null

    // The job that connects and sets up a watch, up to saving it as the one to reconnect.
    private var connectionSetupJob: Job? = null
    private var scanJob: Job? = null
    private var stateJob: Job? = null
    private val metadataCache = FileWatchMetadataCache(context.filesDir.resolve("watch-metadata"))
    private var diagnosticSnapshot: String? = null
    private var actionStore: WatchActionStore? = null
    private val rememberedWatchStore = RememberedWatchStore(context, slot)
    private var rememberedWatch = rememberedWatchStore.load()
    private val reconnectPolicy = ForegroundReconnectPolicy()
    private val companionManager = CompanionWatchManager(context)
    private val backgroundPreferences = BackgroundPreferences(context)
    private var lastBindingNudge = 0L
    private val backgroundPolicy = CompanionBackgroundPolicy().apply {
        enabled = backgroundPreferences.enabled()
    }
    private var observedAddress: String? = null
    private var diagnosticCommands: Map<Int, String> = emptyMap()
    private var disconnecting = false
    internal val backgroundRecovery = BackgroundReconnectController(
        runtimeScope,
        ::backgroundRecoveryConditions,
        ::connectForBackgroundRecovery,
        SystemClock::elapsedRealtime,
    )
    private val bluetoothStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                BluetoothAdapter.STATE_ON -> {
                    backgroundPolicy.resetPresence()
                    restoreBackground("Bluetooth enabled")
                    if (reconnectPolicy.isForeground) {
                        reconnectPolicy.requestReconnect()
                        if (rememberedWatch?.reconnectOnOpen == true) {
                            attemptRememberedConnection()
                        } else {
                            reconnectPolicy.suppress()
                        }
                    }
                }

                BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> {
                    stopScan()
                    backgroundPolicy.resetPresence()
                    backgroundRecovery.reset()
                    refreshBackgroundState()
                    if (state.value.connection != SessionState.DISCONNECTED || state.value.busy) {
                        disconnectSession("Bluetooth turned off")
                    }
                }
            }
        }
    }
    internal val phoneLocation = AndroidBookmarkLocation(context)

    // Action titles of the loaded watch; declared before init (the widget publisher reads them during start-up).
    private val mutableModuleTitles = MutableStateFlow<Map<String, String>>(emptyMap())
    val moduleTitles = mutableModuleTitles.asStateFlow()

    // Titles from before they were kept per watch: one set per watch slot. Each watch takes them over once
    // (WatchActionStore.adoptTitles); the file itself is no longer written.
    private val slotTitles =
        context.getSharedPreferences(if (slot == 0) "module-titles" else "module-titles-$slot", Context.MODE_PRIVATE)
            .all.mapNotNull { (key, value) -> (value as? String)?.let { key to it } }.toMap()

    // Button profiles. Declared before init, which already loads the saved watch's actions.
    private val mutableProfiles = MutableStateFlow<List<ButtonProfile>>(emptyList())
    val profiles = mutableProfiles.asStateFlow()
    private val mutableActiveProfiles = MutableStateFlow(ActiveProfiles())
    val activeProfiles = mutableActiveProfiles.asStateFlow()

    // What stays as it is when a watch profile is put in use.
    private val mutableSharedParts = MutableStateFlow(ProfilePart.SHARED_BY_DEFAULT)
    val sharedParts = mutableSharedParts.asStateFlow()

    // The watch profile whose watch face (alarms) the watch has now; see ProfileSwitch.part. Differs from the one in
    // use while its own part still waits to be written.
    private val mutablePartOwners = MutableStateFlow<Map<ProfilePart, String?>>(emptyMap())
    val partOwners = mutablePartOwners.asStateFlow()

    // What the watch had at the last sync, to tell a change made meanwhile from a write still waiting.
    private var lastFace: List<DialSettings>? = null
    private var lastAlarms: List<WeeklyAlarm>? = null
    private var lastMirrorId: Int? = null

    // Alarm lists asked of the watch for a watch profile and not yet settled: when one lands it is not an edit.
    private val requestedAlarms = mutableListOf<List<WeeklyAlarm>>()
    private var profilePartsRetry: Job? = null
    private var profilePartsRetries = 0

    // Watch profiles and the one in use.
    private val mutableWatchProfiles = MutableStateFlow<List<WatchProfile>>(emptyList())
    val watchProfiles = mutableWatchProfiles.asStateFlow()
    private val mutableActiveWatchProfile = MutableStateFlow<String?>(null)
    val activeWatchProfile = mutableActiveWatchProfile.asStateFlow()

    // Actions kept on the same gesture in every profile ("Mirror on all profiles").
    private val mutableMirrored = MutableStateFlow<Set<WatchAction>>(emptySet())
    val mirrored = mutableMirrored.asStateFlow()
    private var profileJob: Job? = null

    // Profiles belong to the store they were read from, so one watch's buttons are never saved into another
    // watch's profiles while a different watch is being loaded.
    private var profileStore: WatchActionStore? = null
    private var profileSyncJob: Job? = null

    // Automatic watch profiles are put in use only when the rule result changes. The result is saved, so a restart
    // of the app or the phone changes nothing.
    private val automaticSwitch = AutomaticSwitch { result ->
        actionStore?.takeIf { it === profileStore }?.saveRuleResult(result)
    }
    val phoneAlerts = PhoneAlerts(
        context,
        runtimeScope,
        log = ::log,
        connected = { state.value.connection == SessionState.READY },
        phoneDnd = {
            context.getSystemService(NotificationManager::class.java).currentInterruptionFilter !=
                NotificationManager.INTERRUPTION_FILTER_ALL
        },
        watchQuiet = { watchQuietActive() },
        morseWatch = ::morseChime,
    ) { label, pulses, hands ->
        val target = session ?: return@PhoneAlerts null
        if (state.value.connection == SessionState.READY && target.hasCommand(WatchCommand.VIBRATOR_START)) {
            if (hands == null) {
                runtimeScope.launch {
                    runCatching {
                        target.send(WatchCommand.VIBRATOR_START) { WatchProtocol.feedbackVibrations(it, pulses) }
                    }
                }
            } else {
                alertWithHands(label, target, hands) {
                    sendWatchFeedback(target, pulses, { session === target }, {})
                }
            }
        } else {
            null
        }
    }
    private var chimeJob: Job? = null

    /** The hourly chime as Morse code: the hour's digits one after the other, like the Morse time action. */
    private fun morseChime(hour: Int, hands: HandTarget?): Job? {
        val target = session ?: return null
        if (state.value.connection != SessionState.READY || !target.hasCommand(WatchCommand.VIBRATOR_START)) return null
        if (hands != null) {
            return alertWithHands("Hourly chime", target, hands) { sendMorseHour(target, hour) }
        }
        chimeJob?.cancel()
        return runtimeScope.launch { sendMorseHour(target, hour) }.also { chimeJob = it }
    }

    private suspend fun sendMorseHour(target: WatchSession, hour: Int): Boolean {
        for (pattern in MorseTime.hourPatterns(hour)) {
            if (!sendWatchPattern(target, pattern, { session === target }, {})) return false
            delay(MorseTime.digitGapMillis())
        }
        return true
    }

    /**
     * A phone alert with a hand position: queued and shown like a reminder (pulses, then the hands for as long as
     * notification hands show). A watch that stays busy still gets the pulses, only the hands are left out.
     */
    private fun alertWithHands(
        label: String,
        target: WatchSession,
        hands: HandTarget,
        pulse: suspend () -> Boolean,
    ): Job {
        val previous = reminderJob
        return runtimeScope.launch(reminderJobs) {
            previous?.join()
            val heldSince = SystemClock.elapsedRealtime()
            while (!alertEligible() || alertsWorking || presses.waiting) {
                if (session !== target) return@launch
                if (SystemClock.elapsedRealtime() - heldSince > REMINDER_HOLD_MILLIS) {
                    log("$label: watch busy, pulses without hands")
                    runCatching { pulse() }
                    return@launch
                }
                delay(REMINDER_POLL_MILLIS)
            }
            if (session !== target || !connected) return@launch
            showAlert(label, hands, target, pulse)
        }.also { reminderJob = it }
    }

    val healthAccess = AndroidHealthSteps(context)
    val healthSteps = HealthStepsExport(runtimeScope, healthAccess::permitted, healthAccess::write)
    val lostWatch = LostWatchController(
        runtimeScope,
        { reconnectPolicy.isForeground || phoneLocation.backgroundPermitted() },
        phoneLocation::permitted,
        closedByApp = { disconnecting },
        fetch = phoneLocation::fetch,
    )
    private val calibrationMarker =
        context.getSharedPreferences(if (slot == 0) "calibration" else "calibration-$slot", Context.MODE_PRIVATE)
    val calibration: CalibrationController = CalibrationController(
        scope = runtimeScope,
        interrupted = { calibrationMarker.getBoolean(CALIBRATION_INTERRUPTED, false) },
        markInterrupted = { calibrationMarker.edit().putBoolean(CALIBRATION_INTERRUPTED, it).apply() },
        eligible = {
            state.value.connection == SessionState.READY && !disconnecting && !state.value.busy &&
                actionJob?.isActive != true && state.value.activeAction == null &&
                !watchFace.working && !alertsWorking && !schedules.working && !activity.working &&
                modules.none { it.working }
        },
        failed = { target ->
            if (session === target) {
                session?.disconnect()
                modulesDisconnected()
                report(context.getString(R.string.calibration_failed))
            }
        },
        ended = { watchFace.calibrationEnded() },
    )
    val activity: ActivityController = ActivityController(
        scope = runtimeScope,
        eligible = {
            state.value.connection == SessionState.READY && !disconnecting && !state.value.busy &&
                state.value.activeAction == null && !watchFace.working && !alertsWorking &&
                !schedules.working && !calibration.working && modules.none { it.working }
        },
        failed = { target ->
            if (session === target) {
                session?.disconnect()
                modulesDisconnected()
            }
        },
    )
    val reminders = Reminders(context, runtimeScope, ::log, ::remind)

    /** A drink or move reminder is due: pulses, then the chosen hand position as long as notification hands show. */
    private fun remind(kind: ReminderKind, reminder: TimedReminder): Job? {
        val target = session
        reminderSkipReason(kind, reminder, target)?.let {
            log("${kind.key} reminder skipped: $it")
            return null
        }
        // Queued behind a reminder still under way (drink and move often fall due together), then held briefly
        // while the watch is busy, like a notification. All queued ones end on a disconnect.
        val previous = reminderJob
        return runtimeScope.launch(reminderJobs) {
            previous?.join()
            val heldSince = SystemClock.elapsedRealtime()
            while (!alertEligible() || alertsWorking || presses.waiting) {
                if (session !== target) return@launch
                if (SystemClock.elapsedRealtime() - heldSince > REMINDER_HOLD_MILLIS) {
                    log("${kind.key} reminder skipped: watch busy")
                    return@launch
                }
                delay(REMINDER_POLL_MILLIS)
            }
            // The wait may have crossed into quiet hours, Do Not Disturb or a new session.
            val reason = reminderSkipReason(kind, reminder, target)
            if (reason != null || target == null) {
                log("${kind.key} reminder skipped: $reason")
                return@launch
            }
            log("${kind.key} reminder sent")
            showReminder(kind, reminder, target)
        }.also { reminderJob = it }
    }

    private fun reminderSkipReason(kind: ReminderKind, reminder: TimedReminder, target: WatchSession?): String? {
        val sinceSteps = SystemClock.elapsedRealtime() - lastStepRiseAt
        return when {
            target == null || target !== session || !connected -> "watch not connected"

            !notificationsWanted() -> "another watch is the worn one"

            phoneDndActive() -> "phone is in Do Not Disturb"

            watchQuietActive() -> "watch quiet hours"

            // The watch counted steps since the last move reminder was due: nothing to remind of.
            kind == ReminderKind.MOVE && lastStepRiseAt != 0L && sinceSteps < reminder.intervalMinutes * 60_000L ->
                "steps were counted meanwhile"

            else -> null
        }
    }

    /**
     * Pulses, then the hand position. Counted as working (alertsWorking) until the hands are restored, so no module
     * or background write can take the display meanwhile; a press ends the hands early ([presses]). A failed write or
     * restore ends the connection.
     */
    private suspend fun showReminder(kind: ReminderKind, reminder: TimedReminder, target: WatchSession) =
        showAlert("${kind.key} reminder", reminder.hands, target) {
            sendWatchFeedback(target, reminder.pulses, { session === target }, {})
        }

    /**
     * The phone stays awake for as long as hands are shown and brought back: asleep it would leave them where they
     * are until it wakes again. Returns the seconds they are to show; the lease ends with the restore.
     */
    private fun keepHandsAwake(owner: WatchAction): Int {
        val seconds = notifications.settings.value.handSeconds
        watchFace.keepTemporaryDisplayAwake(owner, seconds)
        return seconds
    }

    private suspend fun showAlert(
        label: String,
        hands: HandTarget?,
        target: WatchSession,
        pulse: suspend () -> Boolean,
    ) {
        var shown = false
        val pressed = CompletableDeferred<Unit>()
        reminderPressed = pressed
        reminderShowing = true
        reminderPulsing = true
        try {
            val written = pulse()
            // Notifications wait only for the pulses; the hands are protected by owning the display.
            reminderPulsing = false
            if (!written) {
                if (session === target) failConnectionFromReminder()
                return
            }
            if (hands == null || pressed.isCompleted) return
            shown = watchFace.showMainHands(hands.angles(), WatchAction.REMINDER)
            if (shown) withTimeoutOrNull(keepHandsAwake(WatchAction.REMINDER) * 1000L) { pressed.await() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            log("$label failed: ${error::class.simpleName}")
            if (session === target) failConnectionFromReminder()
        } finally {
            if (shown) {
                withContext(NonCancellable) {
                    val restored = runCatching { watchFace.restore(WatchAction.REMINDER) }.getOrDefault(false)
                    if (!restored && session === target && !disconnecting && target.state.value == SessionState.READY) {
                        log("$label: hands not restored")
                        failConnectionFromReminder()
                    }
                }
            }
            reminderPulsing = false
            reminderShowing = false
        }
    }

    private val reminderJobs = SupervisorJob(runtimeScope.coroutineContext[Job])
    private var reminderJob: Job? = null
    private var reminderShowing = false
    private var reminderPulsing = false

    // Completed by a press: the hands of the reminder or alert under way end, or are not shown at all.
    private var reminderPressed: CompletableDeferred<Unit>? = null

    /** Notification work or a reminder's pulses and hands are under way. */
    private val alertsWorking: Boolean get() = notifications.working || reminderShowing

    private val presses: PressQueue = PressQueue(
        scope = runtimeScope,
        elapsedMillis = SystemClock::elapsedRealtime,
        alerting = { alertsWorking },
        free = { !moduleEnvironment.busy() },
        endHands = {
            notifications.endHands()
            reminderPressed?.complete(Unit)
        },
        handle = ::handleActionEvent,
        dropped = { log("Press dropped: the watch stayed busy") },
    )

    /** The watch is free for a notification or reminder: nothing else is writing to it or owns the display. */
    private fun alertEligible(): Boolean =
        state.value.connection == SessionState.READY && !disconnecting && !state.value.busy &&
            state.value.activeAction == null && !watchFace.working && !schedules.working && !activity.working &&
            !calibration.working && modules.none { it.working }

    private fun failConnectionFromReminder() {
        session?.disconnect()
        modulesDisconnected()
    }

    val schedules: ScheduleController = ScheduleController(
        phoneDnd = ::phoneDndActive,
        nextPhoneAlarm = {
            context.getSystemService(android.app.AlarmManager::class.java)?.nextAlarmClock?.triggerTime?.let {
                LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(it), java.time.ZoneId.systemDefault())
            }
        },
        scope = runtimeScope,
        eligible = {
            state.value.connection == SessionState.READY && !disconnecting && !state.value.busy &&
                state.value.activeAction == null && !watchFace.working && !alertsWorking && !activity.working &&
                !calibration.working && modules.none { it.working }
        },
        failed = { target ->
            if (session === target) {
                session?.disconnect()
                modulesDisconnected()
            }
        },
    )
    val notifications: NotificationRelay = NotificationRelay(
        store = NotificationSettingsStore(context),
        ownPackage = context.packageName,
        scope = runtimeScope,
        watch = { session },
        watchReady = { connected },
        eligible = { alertEligible() && !reminderPulsing },
        pressWaiting = { presses.waiting },
        accessGranted = { NotificationAccess.granted(context) },
        elapsedMillis = SystemClock::elapsedRealtime,
        localTime = LocalDateTime::now,
        showHands = { hands ->
            watchFace.showMainHands(hands, WatchAction.NOTIFICATION).also { shown ->
                if (shown) keepHandsAwake(WatchAction.NOTIFICATION)
            }
        },
        restoreHands = { watchFace.restore(WatchAction.NOTIFICATION) },
        ringingWithPermission = { phoneIsRinging(context) },
        callerNumber = { IncomingCall.number },
        log = ::log,
        worn = { notificationsWanted() },
        profile = ::profileNotifications,
        phoneInUse = {
            context.getSystemService(PowerManager::class.java)?.isInteractive == true &&
                context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false
        },
        phoneDnd = {
            context.getSystemService(NotificationManager::class.java).currentInterruptionFilter !=
                NotificationManager.INTERRUPTION_FILTER_ALL
        },
        failed = { target ->
            if (session === target) {
                session?.disconnect()
                modulesDisconnected()
            }
        },
    )
    val watchFace: DialController = DialController(
        context,
        runtimeScope,
        state,
        { disconnecting },
        failConnection = {
            session?.disconnect()
            modulesDisconnected()
        },
        blocked = { calibration.working },
    )
    val connected get() = state.value.connection == SessionState.READY

    /** The phone's alarm starts: with several watches connected, only the worn one keeps its copy of it. */
    fun phoneAlarmStarted() {
        if (!alarmWanted()) muteWatchAlarm("Phone alarm: another watch is the worn one")
    }

    /** The phone's alarm was stopped or snoozed, on the phone or from a watch: the watch's copy ends with it. */
    fun phoneAlarmEnded() = muteWatchAlarm("Phone alarm ended")

    /**
     * The watch rings its copy of the phone alarm on its own, and neither `vibrator_end` nor a new alarm list ends
     * that. Each buzz is an alert that vibrates through the alarm's slot in `alert_assign`, so the slot is taken
     * away until the watch has finished and given back then. Any other `alert_assign` write in that time (a changed
     * alert setting, a reconnection) leaves it out as well. Should the app die meanwhile, every connection assigns
     * the slots again.
     */
    private fun muteWatchAlarm(reason: String) {
        val target = session ?: return
        val remaining = schedules.mirroredAlarmRingingMillis()
        if (remaining == 0L || alarmMuteJob?.isActive == true || !target.hasCommand(WatchCommand.ALERT_ASSIGN)) return
        log("$reason; the watch's alarm is muted until it has finished")
        alarmMutedUntil = SystemClock.elapsedRealtime() + remaining
        alarmMuteJob = runtimeScope.launch {
            try {
                writeAlertAssign(target, force = true)
                if (target.hasCommand(WatchCommand.VIBRATOR_END)) {
                    target.send(WatchCommand.VIBRATOR_END, WatchProtocol::stopVibration)
                }
                delay(remaining)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                log("Watch alarm not muted: ${error.message}")
            } finally {
                alarmMutedUntil = 0
                withContext(NonCancellable) {
                    // The watch connected now: after a reconnection that is not the session the mute was sent to.
                    val current = session
                    if (current != null && connected) {
                        runCatching { writeAlertAssign(current) }
                            .onSuccess { log("Watch alarm slot assigned again") }
                            .onFailure { log("Alert slots not written: ${it.message}") }
                    }
                }
            }
        }
    }

    private val moduleEnvironment = ModuleEnvironment(
        state = state,
        scope = runtimeScope,
        busy = {
            state.value.busy || watchFace.working || alertsWorking || schedules.working || activity.working ||
                calibration.working
        },
        disconnecting = { disconnecting },
        execute = ::executeModule,
        foreground = { reconnectPolicy.isForeground },
        changed = ::refreshModuleState,
        report = ::report,
        show = { message -> mutableState.update { it.copy(message = message) } },
        reportResource = { report(context.getString(it)) },
        log = ::log,
        failConnection = {
            session?.disconnect()
            modulesDisconnected()
        },
        runAction = { runActionDirect(it) },
        macroChoices = { macroChoices() },
        describeAction = { describeAction(it) },
        phoneAlarmEnded = ::phoneAlarmEnded,
        switchProfile = ::switchProfileFromButton,
        profiles = { profiles.value.map { it.name } },
        switchWatchProfile = ::switchWatchProfileFromButton,
        watchProfiles = { watchProfiles.value.map { it.name } },
        notificationsPaused = { notifications.paused },
        pauseNotifications = { minutes ->
            if (minutes ==
                null
            ) {
                notifications.resume()
            } else {
                notifications.pause(minutes)
            }
        },
    )
    var modules by mutableStateOf(installedModules(context, moduleEnvironment, watchFace))
        private set
    private val copiedScopes = mutableMapOf<WatchAction, CoroutineScope>()
    private var copiedWatchKey: String? = null
    var moduleDataGeneration by mutableStateOf(0)
        private set

    private fun newCopy(action: WatchAction): WatchModule {
        val scope = CoroutineScope(SupervisorJob(runtimeScope.coroutineContext[Job]) + Dispatchers.Main.immediate)
        copiedScopes[action] = scope
        return createModule(context, moduleEnvironment.withScope(scope), watchFace, action)
    }

    private fun reconcileCopies(store: WatchActionStore, deviceKey: String) {
        if (copiedWatchKey != deviceKey) {
            copiedScopes.values.forEach { it.cancel() }
            copiedScopes.clear()
            modules = modules.filter { it.action.number == 1 }
            copiedWatchKey = deviceKey
        }
        val originals = modules.filter { it.action.number == 1 }
        val retained = modules.associateBy { it.action }
        val wanted = store.copies()
        copiedScopes.keys.filter { it !in wanted }.toList().forEach { copiedScopes.remove(it)?.cancel() }
        modules = originals + wanted.map { retained[it] ?: newCopy(it) }
    }

    private fun rebuildFeatures() {
        features = FeatureRegistry(modules.mapNotNull { it.feature }) { state.value.moduleEnablement.isEnabled(it) }
    }

    fun duplicateModule(action: WatchAction): WatchAction? {
        if (state.value.busy || state.value.activeAction != null || disconnecting ||
            modules.any { it.working }
        ) {
            return null
        }
        val store = actionStore ?: return null
        return try {
            val copy = store.addCopy(action.base, reserved = modules.flatMap { it.references })
            val module = newCopy(copy)
            module.load(store.forModule(copy))
            session?.let(module::bind)
            modules = modules + module
            rebuildFeatures()
            copy
        } catch (_: Exception) {
            report(context.getString(R.string.module_change_failed))
            null
        }
    }

    // Button profiles per watch, switched by hand or automatically by time and place.

    private fun loadProfiles(store: WatchActionStore) {
        val saved = store.profiles()
        val active = store.activeProfiles()
        mutableProfiles.value = saved
        mutableMirrored.value = store.mirroredActions()
        val watch = store.watchProfiles()
        mutableWatchProfiles.value = watch
        mutableActiveWatchProfile.value = store.activeWatchProfile()?.takeIf { name -> watch.any { it.name == name } }
        // Saved at once, so rules read from older pusher profiles are kept when those are next saved.
        store.saveWatchProfiles(watch, activeWatchProfile.value)
        mutableActiveProfiles.value =
            ActiveProfiles(active.buttons.filterValues { name -> saved.any { it.name == name } })
        mutableSharedParts.value = store.sharedParts()
        mutablePartOwners.value = ProfilePart.entries.associateWith { store.partOwner(it) }
        lastFace = null
        lastAlarms = null
        requestedAlarms.clear()
        profilePartsRetries = 0
        profileStore = store
        if (store.ruleResultSaved()) automaticSwitch.restore(store.ruleResult()) else automaticSwitch.reset()
        syncActiveProfiles(state.value.assignments)
        syncProfileParts()
        if (profileSyncJob == null) {
            // Started here, not in init: init runs before these properties are initialised.
            profileSyncJob = runtimeScope.launch {
                state.map { it.assignments }.distinctUntilChanged().collect { syncActiveProfiles(it) }
            }
            // Watch face and alarms follow the watch profile in use, and edits to them are saved into it. A write the
            // watch could not take yet is tried again when the watch, the face or the alarms change.
            runtimeScope.launch {
                combine(
                    state.map { Triple(it.connection, it.busy, it.activeAction) }.distinctUntilChanged(),
                    watchFace.state.map { it.configuration.dials to it.busy }.distinctUntilChanged(),
                    schedules.state.map { listOf(it.alarms, it.busy, it.mirrorPhoneAlarm, it.mirrorRemoving) }
                        .distinctUntilChanged(),
                ) { _, _, _ -> }.collect { syncProfileParts() }
            }
            runtimeScope.launch {
                var wanted = phoneAlerts.settings.value.phoneOutOfRange
                phoneAlerts.settings.map {
                    it.phoneOutOfRange to it.alertSlots
                }.distinctUntilChanged().drop(1).collect {
                    // Switching the alert on again is the user's way to end a pause.
                    if (it.first && !wanted) linkDrops.reset()
                    wanted = it.first
                    val target = session
                    if (target != null && state.value.connection == SessionState.READY) {
                        // The user changed it, so it is written even when it is being switched off.
                        runCatching { writeAlertAssign(target, force = true) }
                            .onFailure { log("Alert slots not written: ${it.message}") }
                    }
                }
            }
            runtimeScope.launch {
                combine(state.map { it.assignments }.distinctUntilChanged(), moduleTitles) { assignments, titles ->
                    assignments to titles
                }.collect { (assignments, titles) -> publishWidget(assignments, titles) }
            }
        }
        profileJob?.cancel()
        profileJob = runtimeScope.launch {
            while (true) {
                autoSwitchProfile()
                delay(PROFILE_CHECK_MILLIS)
            }
        }
    }

    private fun persistProfiles() {
        actionStore?.takeIf { it === profileStore }?.saveProfiles(profiles.value, activeProfiles.value)
    }

    /**
     * Saves the current buttons as a new profile [name] and puts it in use on all buttons; false if the name is taken
     * or not valid ([ProfileCodec.validName]).
     */
    fun saveCurrentAsProfile(name: String): Boolean {
        val clean = name.trim().take(MAX_TITLE_LENGTH).ifEmpty { return false }
        if (!ProfileCodec.validName(clean) || profiles.value.any { it.name == clean }) return false
        mutableProfiles.value = profiles.value + ButtonProfile(clean, state.value.assignments)
        mutableActiveProfiles.value = ActiveProfiles.everywhere(clean)
        persistProfiles()
        return true
    }

    /** Deletes a pusher profile and returns how to bring it back. */
    fun deleteProfileWithUndo(name: String): () -> Unit {
        val index = profiles.value.indexOfFirst { it.name == name }
        val profile = profiles.value.getOrNull(index)
        val activeBefore = activeProfiles.value
        val watchProfilesBefore = watchProfiles.value
        val watch = state.value.selectedWatchAddress
        deleteProfile(name)
        val activeAfter = activeProfiles.value
        val watchProfilesAfter = watchProfiles.value
        return undo@{
            // Another saved watch loaded since: its profiles are not the ones the deletion changed.
            if (profile == null || watch == null || state.value.selectedWatchAddress != watch ||
                profiles.value.any { it.name == name }
            ) {
                return@undo
            }
            mutableProfiles.value = profiles.value.toMutableList().apply { add(index.coerceAtMost(size), profile) }
            // Only what the deletion itself changed is put back, not what was edited since.
            if (activeProfiles.value == activeAfter) mutableActiveProfiles.value = activeBefore
            persistProfiles()
            if (watchProfiles.value == watchProfilesAfter) {
                mutableWatchProfiles.value = watchProfilesBefore
                persistWatchProfiles()
            }
        }
    }

    fun deleteProfile(name: String) {
        mutableProfiles.value = profiles.value.filterNot { it.name == name }
        mutableActiveProfiles.value = dropActive(name)
        persistProfiles()
        // Watch profiles that used it keep that pusher as it is.
        mutableWatchProfiles.value =
            watchProfiles.value.map { it.copy(pushers = it.pushers.filterValues { p -> p != name }) }
        persistWatchProfiles()
    }

    private fun persistWatchProfiles() {
        actionStore?.takeIf { it === profileStore }?.saveWatchProfiles(watchProfiles.value, activeWatchProfile.value)
    }

    /**
     * A new watch profile that gives each pusher the pusher profile it uses now; false if the name is taken or not
     * valid ([ProfileCodec.validName]).
     */
    fun createWatchProfile(name: String): Boolean {
        val clean = name.trim().take(MAX_TITLE_LENGTH).ifEmpty { return false }
        if (!ProfileCodec.validName(clean) || watchProfiles.value.any { it.name == clean }) return false
        mutableWatchProfiles.value = watchProfiles.value + WatchProfile(clean, activeProfiles.value.buttons)
        persistWatchProfiles()
        return true
    }

    fun updateWatchProfile(profile: WatchProfile) {
        mutableWatchProfiles.value = watchProfiles.value.map { if (it.name == profile.name) profile else it }
        persistWatchProfiles()
    }

    /** Deletes a watch profile and returns how to bring it back. */
    fun deleteWatchProfileWithUndo(name: String): () -> Unit {
        val index = watchProfiles.value.indexOfFirst { it.name == name }
        val profile = watchProfiles.value.getOrNull(index)
        val wasInUse = activeWatchProfile.value == name
        val watch = state.value.selectedWatchAddress
        deleteWatchProfile(name)
        return undo@{
            if (profile == null || watch == null || state.value.selectedWatchAddress != watch ||
                watchProfiles.value.any { it.name == name }
            ) {
                return@undo
            }
            mutableWatchProfiles.value =
                watchProfiles.value.toMutableList().apply { add(index.coerceAtMost(size), profile) }
            if (wasInUse && activeWatchProfile.value == null) mutableActiveWatchProfile.value = name
            persistWatchProfiles()
            syncProfileParts()
        }
    }

    fun deleteWatchProfile(name: String) {
        mutableWatchProfiles.value = watchProfiles.value.filterNot { it.name == name }
        if (activeWatchProfile.value == name) mutableActiveWatchProfile.value = null
        persistWatchProfiles()
        syncProfileParts()
    }

    /**
     * Uses a watch profile: its pusher profiles on their pushers (the others keep theirs) and its notification
     * limit. Used by hand it holds until a time or place rule gives another result.
     */
    fun applyWatchProfile(name: String, byHand: Boolean = true): Boolean {
        val watch = watchProfiles.value.firstOrNull { it.name == name } ?: return false
        val store = actionStore?.takeIf { it === profileStore } ?: return false
        if (state.value.activeAction != null || state.value.busy || disconnecting) return false
        val available = modules.map { it.action }.toSet()
        val usable = profiles.value.map { p -> p.copy(assignments = p.assignments.filter { it.action in available }) }
        val (assignments, active) = ProfileSwitch.applyWatch(
            watch,
            usable,
            state.value.assignments,
            activeProfiles.value,
        )
        store.saveAssignments(assignments)
        // In use before the buttons change, so the change is saved into these profiles and not the ones before.
        mutableActiveProfiles.value = active
        mutableState.update { it.copy(assignments = assignments) }
        syncActiveProfiles(assignments)
        persistProfiles()
        mutableActiveWatchProfile.value = watch.name
        persistWatchProfiles()
        if (byHand) automaticSwitch.settle(automaticProfile()?.name)
        log("Watch profile applied: ${watch.name}")
        syncProfileParts()
        return true
    }

    /** No watch profile in use (nothing is limited); a time or place rule takes over only when its result changes. */
    fun stopWatchProfile() {
        mutableActiveWatchProfile.value = null
        persistWatchProfiles()
        automaticSwitch.settle(automaticProfile()?.name)
        syncProfileParts()
    }

    private fun dropActive(name: String): ActiveProfiles = activeProfiles.value.without(name)

    /** Puts a profile on [button], or on all buttons when it is null; the other buttons keep theirs. */
    fun applyProfile(name: String, button: WatchButton? = null): Boolean {
        val profile = profiles.value.firstOrNull { it.name == name } ?: return false
        val store = actionStore?.takeIf { it === profileStore } ?: return false
        if (state.value.activeAction != null || state.value.busy || disconnecting) return false
        val available = modules.map { it.action }.toSet()
        val usable = profile.copy(assignments = profile.assignments.filter { it.action in available })
        val assignments = ProfileSwitch.apply(usable, state.value.assignments, button)
        store.saveAssignments(assignments)
        // In use before the buttons change, so the change is saved into this profile and not the one before.
        mutableActiveProfiles.value = ProfileSwitch.activate(activeProfiles.value, profile.name, button)
        mutableState.update { it.copy(assignments = assignments) }
        syncActiveProfiles(assignments)
        persistProfiles()
        log("Button profile applied: ${profile.name}" + (button?.let { " on ${it.name}" } ?: ""))
        return true
    }

    /** Whether [part] stays as it is when a watch profile is put in use. */
    fun setPartShared(part: ProfilePart, shared: Boolean) {
        val store = actionStore?.takeIf { it === profileStore } ?: return
        mutableSharedParts.value = if (shared) sharedParts.value + part else sharedParts.value - part
        store.saveSharedParts(sharedParts.value)
        // What the watch has now belongs to the watch profile in use, not to what that profile saved long ago.
        setPartOwner(store, part, activeWatchProfile.value.takeIf { !shared })
        // What was asked for another profile no longer says anything about what the watch has.
        if (part == ProfilePart.ALARMS) requestedAlarms.clear()
        syncProfileParts()
    }

    /**
     * A write of a watch profile's face or alarms was refused: the watch is busy with something (an activity sync, a
     * module, an alert) whose end does not start a sync. Tried again shortly while connected; a new connection
     * syncs anyway.
     */
    private fun retryProfileParts() {
        if (state.value.connection != SessionState.READY || profilePartsRetry?.isActive == true) return
        // A refusal that does not end (a face the watch cannot show) is not tried again for ever.
        if (profilePartsRetries >= PROFILE_PARTS_RETRIES) return
        profilePartsRetries++
        profilePartsRetry = runtimeScope.launch {
            delay(PROFILE_PARTS_RETRY_MILLIS)
            profilePartsRetry = null
            syncProfileParts()
        }
    }

    private fun setPartOwner(store: WatchActionStore, part: ProfilePart, owner: String?) {
        mutablePartOwners.value = partOwners.value + (part to owner)
        store.savePartOwner(part, owner)
    }

    /**
     * Brings watch face and alarms in line with the watch profile in use, when they are not shared by all watch
     * profiles, and saves edits to them into that profile.
     */
    private fun syncProfileParts() {
        val store = actionStore?.takeIf { it === profileStore } ?: return
        val active = watchProfiles.value.firstOrNull { it.name == activeWatchProfile.value }
        var changed = active
        // Tracked on every sync, also while a part is shared or not managed, so the first sync after that changes
        // still tells an edit from a write that waits.
        val face = watchFace.state.value.configuration
        val faceEdited = lastFace != null && lastFace != face.dials
        lastFace = face.dials
        val schedule = schedules.state.value
        // Slot 8 belongs to the phone's alarm while it is mirrored (or its copy is still being removed); otherwise it
        // is an alarm like the others.
        val mirrorId = MIRROR_ALARM_ID.takeIf { schedule.mirrorPhoneAlarm || schedule.mirrorRemoving }
        val (mirrored, own) = schedule.alarms.partition { it.id == mirrorId }
        // Slot 8 changed sides (mirroring switched, or the copy's removal landed): what the watch has then is not
        // the profile's, so it is written again rather than saved, and not counted as an edit.
        val mirrorSwitched = lastAlarms != null && mirrorId != lastMirrorId
        // Not an edit: a list this sync asked for landing late, or slot 8 changing sides.
        val alarmsEdited = lastAlarms != null && lastAlarms != own && own !in requestedAlarms && !mirrorSwitched
        lastAlarms = own
        lastMirrorId = mirrorId
        if (ProfilePart.WATCH_FACE !in sharedParts.value) {
            val faceOwner = partOwners.value[ProfilePart.WATCH_FACE]
            val step = ProfileSwitch.part(active?.name, faceOwner, active?.face, face.dials, faceEdited)
            step.store?.let { changed = changed?.copy(face = it) }
            // The owner is set only when nothing is written: the write's own sync (it runs at once) sets it then.
            val write = step.write
            if (write != null) {
                if (!watchFace.save(face.copy(dials = write))) retryProfileParts()
            } else if (step.owner != faceOwner) {
                setPartOwner(store, ProfilePart.WATCH_FACE, step.owner)
            }
        }
        // Only alarms this app manages; the mirrored phone alarm is not part of a profile.
        val alarmsFollow = ProfilePart.ALARMS !in sharedParts.value && schedule.alarmsConfigured &&
            schedule.manages(ManagedSchedule.ALARMS)
        if (!alarmsFollow && !schedule.busy) requestedAlarms.clear()
        if (alarmsFollow) {
            val saved = changed?.alarms?.filterNot { it.id == mirrorId }
            val alarmsOwner = partOwners.value[ProfilePart.ALARMS]
            val step = ProfileSwitch.part(
                active?.name,
                alarmsOwner,
                saved,
                own,
                alarmsEdited,
                requested = own in requestedAlarms || mirrorSwitched,
            )
            step.store?.let { changed = changed?.copy(alarms = it) }
            val write = step.write
            if (write != null) {
                if (schedules.saveAlarms((write + mirrored).sortedBy { alarm -> alarm.id })) {
                    if (write !in requestedAlarms) requestedAlarms += write
                } else {
                    retryProfileParts()
                }
            } else {
                // Kept while a write is still on its way: when it lands it is known for what it is.
                if (!schedule.busy) requestedAlarms.clear()
                profilePartsRetries = 0
                if (step.owner != alarmsOwner) setPartOwner(store, ProfilePart.ALARMS, step.owner)
            }
        }
        val updated = changed
        if (updated != null && updated != active) {
            mutableWatchProfiles.value = watchProfiles.value.map { if (it.name == updated.name) updated else it }
            persistWatchProfiles()
        }
    }

    /** Picked by hand on the Pushers page; the watch profile in use stays. */
    fun chooseProfile(name: String, button: WatchButton? = null): Boolean = applyProfile(name, button)

    /**
     * Saves [action] on [trigger] in [profileName], a profile the trigger's button does not use now; the current
     * buttons only lose [previous]. Module settings are saved as on the normal path.
     */
    fun saveModuleInProfile(
        profileName: String,
        action: WatchAction,
        trigger: ActionTrigger,
        previous: ActionTrigger?,
        enabled: Boolean,
        configuration: ModuleConfiguration = ModuleConfiguration {},
    ): Boolean {
        val profile = profiles.value.firstOrNull { it.name == profileName } ?: return false
        if (actionStore !== profileStore) return false
        if (profile.assignments.any { it.trigger == trigger && it.action != action }) {
            report(context.getString(R.string.assignment_conflict))
            return false
        }
        // Saved into one profile only, so it is no longer mirrored.
        if (!saveModuleConfiguration(action, null, previous, enabled, configuration, mirror = false)) return false
        // Read again: saving above already updated the profiles in use.
        val current = profiles.value.firstOrNull { it.name == profileName } ?: return true
        val updated = current.copy(
            assignments = current.assignments.filterNot { it.trigger == trigger || it.action == action } +
                ActionAssignment(trigger, action),
        )
        mutableProfiles.value = profiles.value.map { if (it.name == profileName) updated else it }
        persistProfiles()
        return true
    }

    /**
     * Keeps the profiles in use in step with button edits, so switching back restores them, and mirrored actions
     * on the same gesture in every profile.
     */
    private fun syncActiveProfiles(assignments: List<ActionAssignment>) {
        if (actionStore !== profileStore) return
        val followed = ProfileSwitch.mirror(
            ProfileSwitch.follow(profiles.value, activeProfiles.value, assignments),
            assignments,
            mirrored.value,
        )
        if (followed == profiles.value) return
        mutableProfiles.value = followed
        persistProfiles()
    }

    /**
     * What the watch profile in use lets through to the watch. One with a time or place rule only limits while that
     * rule holds (its pusher profiles stay until another watch profile takes over, the limit does not).
     */
    private fun profileNotifications(): ProfileNotifications {
        val watch = watchProfiles.value.firstOrNull { it.name == activeWatchProfile.value }
            ?: return ProfileNotifications.ALL
        if (watch.notifications == ProfileNotifications.ALL || !watch.automatic) return watch.notifications
        val now = LocalDateTime.now()
        val here = if (watch.place != null) phoneLocation.lastKnown() else null
        val holds = watch.matches(now.hour * 60 + now.minute, now.dayOfWeek.value, here)
        return if (holds) watch.notifications else ProfileNotifications.ALL
    }

    /**
     * Switch profile action: puts [target], or when it is null the next profile in list order, on [button] (null =
     * on all buttons). Returns the profile's place in the list (from 1), or null when nothing was switched.
     */
    private fun switchProfileFromButton(target: String?, button: WatchButton?): SwitchedProfile? {
        val names = profiles.value.map { it.name }
        val current = if (button == null) activeProfiles.value.all else activeProfiles.value.of(button)
        val name = if (target != null) target.takeIf { it in names } else ProfileSwitch.next(names, current)
        if (name == null) return null
        if (!applyProfile(name, button)) return null
        return SwitchedProfile(names.indexOf(name) + 1, button)
    }

    /**
     * Switch watch profile action: uses [target], or when it is null the next watch profile in list order. Like a
     * choice by hand it holds until a time or place rule gives another result. Returns its place in the list (from
     * 1), or null when nothing was switched.
     */
    private fun switchWatchProfileFromButton(target: String?): Int? {
        val names = watchProfiles.value.map { it.name }
        val name = if (target !=
            null
        ) {
            target.takeIf { it in names }
        } else {
            ProfileSwitch.next(names, activeWatchProfile.value)
        }
        if (name == null || !applyWatchProfile(name)) return null
        return names.indexOf(name) + 1
    }

    private fun automaticProfile(): WatchProfile? {
        val automatic = watchProfiles.value.filter { it.automatic }
        if (automatic.isEmpty()) return null
        val now = LocalDateTime.now()
        val here = if (automatic.any { it.place != null }) phoneLocation.lastKnown() else null
        return ProfileSelection.select(automatic, now.hour * 60 + now.minute, now.dayOfWeek.value, here)
    }

    private fun autoSwitchProfile() {
        val match = automaticProfile()?.name
        // Not settled when it could not be applied (watch busy), so the next check tries again.
        if (automaticSwitch.due(match, activeWatchProfile.value) && match != null &&
            applyWatchProfile(match, byHand = false)
        ) {
            automaticSwitch.settle(match)
        }
    }

    fun currentPlace(): Pair<Double, Double>? = phoneLocation.lastKnown()

    /** Cheat-sheet text for the home-screen widget: one line per gesture, grouped by button. */
    private fun publishWidget(assignments: List<ActionAssignment>, titles: Map<String, String>) {
        val text = WatchButton.entries.mapNotNull { button ->
            val lines = assignments.filter { it.trigger.button == button }.sortedBy { it.trigger.gesture.wireId }.map {
                val module = modules.firstOrNull { module -> module.action == it.action }
                val title = titles[it.action.name]?.takeIf { t -> t.isNotBlank() }
                    ?: module?.let { m -> context.getString(m.title) } ?: it.action.name
                "  ${context.getString(gestureLabelRes(it.trigger.gesture))}: $title"
            }
            if (lines.isEmpty()) {
                null
            } else {
                (
                    listOf(
                        context.getString(buttonLabelRes(button)),
                    ) + lines
                    ).joinToString("\n")
            }
        }.joinToString("\n")
        val watchName = state.value.savedWatches.firstOrNull { it.address == currentAddress }?.name
            ?.takeIf { it.isNotBlank() } ?: context.getString(R.string.multi_watch_slot, slot + 1)
        runCatching {
            GestureWidget.publish(context, slot, watchName, text.ifEmpty { context.getString(R.string.widget_empty) })
        }
    }

    /**
     * Runs one action instance as a step of a macro, as if it had been pressed. Macros cannot run macros,
     * so a macro can never loop into itself.
     */
    private fun runActionDirect(action: WatchAction): Boolean {
        if (action.base == WatchAction.MACRO || state.value.connection != SessionState.READY) return false
        val module = modules.firstOrNull { it.action == action } ?: return false
        // A step has no press of its own; it runs as a plain press, so an action on a hold gesture does one step and
        // waits for no release. Tasker / intent only reports the press: it gets the gesture the instance itself is on.
        val saved = state.value.assignments + profiles.value.flatMap { it.assignments }
        val trigger = saved.firstOrNull { it.action == action }?.trigger
            ?.takeIf { action.base == WatchAction.INTENT_BROADCAST }
            ?: ActionTrigger(WatchButton.TOP, WatchGesture.PRESS)
        // Through the registry, like a pusher press, so a disabled action does not run from a macro either.
        return features?.execute(action) {
            module.onEvent(
                WatchButtonEvent(trigger.button.wireId, trigger.gesture.wireId),
                ActionAssignment(trigger, action),
            )
        } ?: false
    }

    /** Actions without settings (their original instance) plus every instance that is on a button; never macros. */
    private fun macroChoices(): List<WatchAction> {
        val simple = setOf(
            WatchAction.FLASHLIGHT, WatchAction.PHONE_DND, WatchAction.MUTE_PHONE, WatchAction.MEDIA_PLAY_PAUSE,
            WatchAction.MEDIA_PLAY, WatchAction.MEDIA_NEXT_TRACK, WatchAction.MEDIA_PREVIOUS_TRACK,
            WatchAction.VOLUME_UP,
            WatchAction.VOLUME_DOWN,
            WatchAction.FIND_PHONE,
            WatchAction.LOCATION_BOOKMARK,
            WatchAction.QUIET_CALL,
            WatchAction.OPEN_CAMERA, WatchAction.SLIDE_NEXT, WatchAction.SLIDE_PREVIOUS,
        )
        val assigned = state.value.assignments.map { it.action }
        return (modules.map { it.action }.filter { it in simple } + assigned)
            .filter { it.base != WatchAction.MACRO }.distinct()
    }

    private fun describeAction(action: WatchAction): String {
        val module = modules.firstOrNull { it.action == action }
        if (module == null) {
            // A macro step whose instance was removed: named after its type, so the list says what is missing.
            val type = modules.firstOrNull { it.action == action.base }?.let { context.getString(it.title) }
            return context.getString(R.string.macro_step_removed, type ?: action.name)
        }
        return moduleTitles.value[action.name]?.takeIf { it.isNotBlank() } ?: context.getString(module.title)
    }

    /** A fresh, unconfigured instance of an action type with no title (the catalogue is a list of templates). */
    fun newModuleInstance(action: WatchAction): WatchAction? {
        removeUnassignedCopies()
        return duplicateModule(action.base)?.also {
            setModuleTitle(it, "")
            unsavedInstances += it
        }
    }

    // Instances started from the catalogue in this run and never saved. Only these are dropped when they have no
    // pusher; a saved copy keeps its settings and is listed on the Pushers page until it is assigned again.
    private val unsavedInstances = mutableSetOf<WatchAction>()

    /** Drops catalogue instances that were opened but never saved and have no pusher. */
    fun removeUnassignedCopies() {
        // Actions used by any profile stay, even when the active buttons do not use them.
        val saved = profiles.value.flatMap { it.assignments }
        val assigned = (state.value.assignments + saved).map { it.action }.toSet() +
            modules.flatMap { it.references }
        modules.filter { it.action.number > 1 && it.action !in assigned && it.action in unsavedInstances }.forEach {
            if (removeModule(it.action)) {
                setModuleTitle(it.action, "")
                unsavedInstances -= it.action
            }
        }
    }

    /**
     * Takes [action] away like Remove on its page (an original only leaves its pusher, a copy goes with its
     * settings) and returns how to put it back; null when nothing was removed. Enabled stays as it is saved: an
     * unsaved switch on the page is not part of Remove.
     */
    fun removeModuleWithUndo(action: WatchAction, previous: ActionTrigger?): (() -> Boolean)? {
        val store = actionStore ?: return null
        val triggers = state.value.assignments.filter { it.action == action }
        val title = moduleTitles.value[action.name]
        val wasMirrored = action in mirrored.value
        val wasEnabled = state.value.moduleEnablement.isEnabled(action)
        val settings = if (action.number > 1) store.copySettings(action) else emptyMap()
        val removed = if (action.number == 1) {
            // Nothing to take away once the action is no longer on that gesture (the buttons changed meanwhile).
            triggers.any { it.trigger == previous } && saveModuleConfiguration(action, null, previous, wasEnabled)
        } else {
            removeModule(action)
        }
        if (!removed) return null
        // A copy another profile still uses stays, and so does its title.
        val dropped = modules.none { it.action == action }
        if (dropped || action.number == 1) setModuleTitle(action, "")
        return { restoreModule(store, action, triggers, title, wasMirrored, wasEnabled, settings.takeIf { dropped }) }
    }

    /** [settings] is set for a copy that was dropped altogether and has to be created again. */
    private fun restoreModule(
        store: WatchActionStore,
        action: WatchAction,
        triggers: List<ActionAssignment>,
        title: String?,
        wasMirrored: Boolean,
        wasEnabled: Boolean,
        settings: Map<String, Any?>?,
    ): Boolean {
        if (actionStore !== store || state.value.busy || state.value.activeAction != null || disconnecting ||
            modules.any { it.working }
        ) {
            return false
        }
        return try {
            if (settings != null) {
                // The number went to a new copy meanwhile.
                if (modules.any { it.action == action }) return false
                store.restoreCopy(action, settings, wasEnabled)
                val module = newCopy(action)
                module.load(store.forModule(action))
                session?.let(module::bind)
                modules = modules + module
                rebuildFeatures()
            }
            if (wasMirrored && action !in mirrored.value) {
                mutableMirrored.value = mirrored.value + action
                store.saveMirroredActions(mirrored.value)
            }
            val taken = state.value.assignments.map { it.trigger }.toSet()
            val assignments = state.value.assignments + triggers.filter { it.trigger !in taken }
            store.saveAssignments(assignments)
            mutableState.update { it.copy(assignments = assignments, moduleEnablement = store.moduleEnablement()) }
            title?.let { setModuleTitle(action, it) }
            true
        } catch (_: Exception) {
            report(context.getString(R.string.module_change_failed))
            false
        }
    }

    fun removeModule(action: WatchAction): Boolean {
        if (action.number == 1 || state.value.busy || state.value.activeAction != null || disconnecting ||
            modules.any { it.working }
        ) {
            return false
        }
        val store = actionStore ?: return false
        return try {
            val module = modules.singleOrNull { it.action == action } ?: return false
            // Another profile still uses this copy: it only leaves the current buttons and keeps its settings.
            val remaining = state.value.assignments.filterNot { it.action == action }
            // A mirrored copy leaves every profile with it.
            val kept = action !in mirrored.value &&
                ProfileSwitch.follow(profiles.value, activeProfiles.value, remaining)
                    .any { profile -> profile.assignments.any { it.action == action } }
            if (kept) {
                store.saveAssignments(remaining)
                mutableState.update { it.copy(assignments = remaining) }
                report(context.getString(R.string.module_kept_for_profiles))
                return true
            }
            module.deactivate()
            store.removeCopy(action)
            // A mirrored copy leaves every profile, and a later copy with the same number starts unmirrored.
            if (action in mirrored.value) {
                mutableMirrored.value = mirrored.value - action
                mutableProfiles.value = profiles.value.map { profile ->
                    profile.copy(assignments = profile.assignments.filterNot { it.action == action })
                }
                persistProfiles()
            }
            copiedScopes.remove(action)?.cancel()
            modules = modules.filterNot { it.action == action }
            rebuildFeatures()
            mutableState.update {
                it.copy(assignments = store.assignments(), moduleEnablement = store.moduleEnablement())
            }
            true
        } catch (_: Exception) {
            report(context.getString(R.string.module_change_failed))
            false
        }
    }

    private fun modulesDisconnected() {
        lostWatch.disconnected()
        calibration.disconnected()
        schedules.disconnected()
        activity.disconnected()
        notifications.cancelPending()
        reminderJobs.cancelChildren()
        presses.clear()
        watchFace.disconnected()
        modules.forEach { it.onDisconnected() }
    }

    private fun refreshModuleState() {
        mutableState.update {
            it.copy(activeAction = modules.firstOrNull { module -> module.active }?.action, message = null)
        }
        backgroundRecovery.refresh()
    }

    private fun executeModule(action: WatchAction, block: () -> Unit): Boolean {
        if (disconnecting || alertsWorking || schedules.working || activity.working || calibration.working ||
            state.value.connection != SessionState.READY
        ) {
            return false
        }
        val active = state.value.activeAction
        if (active != null && active != action) return false
        return features?.execute(action, block) ?: false
    }

    private val phoneDndReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            runtimeScope.launch { schedules.phoneDndChanged() }
        }
    }

    private val phoneAlarmReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            runtimeScope.launch { schedules.phoneAlarmChanged() }
        }
    }

    init {
        // The setting is shared, so this also follows a change made on another watch slot.
        runtimeScope.launch { logSettings.drop(1).collect { diagnosticLog.settingsChanged() } }
        log("${context.getString(R.string.app_name)} ${BuildConfig.VERSION_NAME}; Android API ${Build.VERSION.SDK_INT}")
        // Read directly: init runs before the vibration properties declared further down are initialised.
        WatchProtocol.strongerVibrations =
            context.getSharedPreferences("vibration", Context.MODE_PRIVATE).getBoolean("stronger", false)
        runCatching {
            val crash = KronabyApplication.crashFile(context)
            if (crash.isFile) {
                log("Previous crash (review before sharing):\n${crash.readText()}")
                crash.delete()
            }
        }
        rememberedWatch?.let {
            loadActions(it.address)
            mutableState.update { state -> state.copy(hasRememberedWatch = true, reconnectOnOpen = it.reconnectOnOpen) }
            log("Saved watch selection loaded; identifier omitted")
        }
        refreshBackgroundState()
        refreshSavedWatches()
        ContextCompat.registerReceiver(
            context,
            bluetoothStateReceiver,
            IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_EXPORTED,
        )
        ContextCompat.registerReceiver(
            context,
            phoneAlarmReceiver,
            IntentFilter(android.app.AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        ContextCompat.registerReceiver(
            context,
            phoneDndReceiver,
            IntentFilter(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        restoreBackground("process initialized")
    }

    /**
     * The slot's other saved watches shared its titles too; they get theirs before one of them is edited or copied
     * from. Called once every slot has loaded its own watch: a watch saved in two slots keeps the titles of the slot
     * it is used in.
     */
    internal fun adoptSlotTitles() {
        if (slotTitles.isEmpty()) return
        rememberedWatchStore.watches().forEach { WatchActionStore(context, it.address).adoptTitles(slotTitles) }
    }

    /**
     * The watch slot was removed: receivers, loops and the log end here, and what was kept under the slot's number
     * (log file, battery warning level) is dropped, so a later slot with that number starts clean.
     */
    fun close() {
        listOf(bluetoothStateReceiver, phoneAlarmReceiver, phoneDndReceiver).forEach { receiver ->
            runCatching { context.unregisterReceiver(receiver) }
        }
        diagnosticLog.close()
        phoneAlerts.forgetWatchBattery(slot)
        runtimeScope.launch {
            // A connection that is still being closed finishes its cleanup on the watch first.
            while (disconnecting) delay(CLOSE_POLL_MILLIS)
            runtimeScope.cancel()
        }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            runtimeScope.launch {
                if (!state.value.scanning || !BluetoothPermissions.canScan(context)) return@launch
                try {
                    val device = result.device
                    val record = result.scanRecord
                    val name = record?.deviceName ?: device.name
                    val manufacturers = record?.manufacturerSpecificData
                    val manufacturerIds = if (manufacturers == null) {
                        emptySet()
                    } else {
                        (0 until manufacturers.size()).filter { manufacturers.valueAt(it).isNotEmpty() }
                            .map { manufacturers.keyAt(it) }.toSet()
                    }
                    val serviceUuids = record?.serviceUuids.orEmpty().map { it.uuid.toString() }.toSet()
                    devices[device.address] = device
                    val item = DeviceListing(
                        id = device.address,
                        name = name,
                        signal = result.rssi,
                        paired = device.bondState == BluetoothDevice.BOND_BONDED,
                        watchCandidate = WatchDiscovery.isCandidate(name, manufacturerIds, serviceUuids),
                    )
                    mutableState.update { it.copy(devices = mergeDeviceListings(it.devices, listOf(item))) }
                } catch (_: SecurityException) {
                    stopScan()
                    permissionDenied()
                }
            }
        }

        override fun onScanFailed(errorCode: Int) {
            runtimeScope.launch {
                stopScan()
                report(context.getString(R.string.bluetooth_scan_failed, errorCode))
            }
        }
    }

    fun permissionDenied() = report(context.getString(R.string.permissions_denied))

    fun refreshKnownDevices() {
        if (!BluetoothPermissions.canConnect(context)) return permissionDenied()
        if (state.value.connection != SessionState.DISCONNECTED || state.value.busy) return
        try {
            val manager = context.getSystemService(BluetoothManager::class.java)
            val bluetooth = checkNotNull(manager?.adapter) { context.getString(R.string.bluetooth_unavailable) }
            check(bluetooth.isEnabled) { context.getString(R.string.bluetooth_off_list) }
            val paired = bluetooth.bondedDevices.orEmpty().filter { it.type != BluetoothDevice.DEVICE_TYPE_CLASSIC }
            // Phone-wide GATT state; this does not mean our app owns an active connection.
            val connected = manager.getConnectedDevices(BluetoothProfile.GATT)
            val connectedIds = connected.map { it.address }.toSet()
            val pairedIds = paired.map { it.address }.toSet()
            val known = (paired + connected).distinctBy { it.address }.map { device ->
                devices[device.address] = device
                DeviceListing(
                    id = device.address,
                    name = device.name,
                    paired = device.address in pairedIds,
                    connectedToPhone = device.address in connectedIds,
                    watchCandidate = WatchDiscovery.isCandidate(device.name, emptySet(), emptySet()),
                )
            }
            mutableState.update { old ->
                val scanned = old.devices.filter { it.signal != null }
                    .map { it.copy(paired = false, connectedToPhone = false) }
                old.copy(devices = mergeDeviceListings(scanned, known), message = null)
            }
            log("Listed ${known.size} paired or phone-connected BLE devices; identifiers omitted")
        } catch (error: Exception) {
            report(error.message ?: context.getString(R.string.paired_list_failed))
        }
    }

    fun scan() {
        if (!BluetoothPermissions.canScan(context)) return permissionDenied()
        if (state.value.busy || state.value.connection != SessionState.DISCONNECTED) return
        reconnectPolicy.suppress()
        stopScan()
        devices.clear()
        mutableState.update { it.copy(devices = emptyList()) }
        refreshKnownDevices()
        try {
            check(adapter?.isEnabled == true) { context.getString(R.string.bluetooth_off_scan) }
            if (Build.VERSION.SDK_INT < 31) {
                check(Settings.Secure.getInt(context.contentResolver, Settings.Secure.LOCATION_MODE, 0) != 0) {
                    context.getString(R.string.location_services_scan)
                }
            }
            val scanner = checkNotNull(adapter?.bluetoothLeScanner) { context.getString(R.string.scan_unavailable) }
            mutableState.update { it.copy(scanning = true, message = null) }
            scanner.startScan(scanCallback)
            scanJob = runtimeScope.launch {
                delay(SCAN_DURATION_MILLIS)
                stopScan()
                if (state.value.devices.none { it.signal != null }) {
                    report(context.getString(R.string.scan_none_found))
                }
            }
        } catch (error: Exception) {
            stopScan()
            report(error.message ?: context.getString(R.string.scan_start_failed))
        }
    }

    fun stopScan() {
        scanJob?.cancel()
        scanJob = null
        if (state.value.scanning) runCatching { adapter?.bluetoothLeScanner?.stopScan(scanCallback) }
        mutableState.update { it.copy(scanning = false) }
    }

    fun connect(id: String) {
        if (!BluetoothPermissions.canConnect(context)) {
            log("Connect skipped: Bluetooth permission missing")
            return permissionDenied()
        }
        if (!canBeginConnection()) {
            log("Connect skipped: busy or not disconnected (${state.value.connection})")
            return
        }
        val device = devices[id] ?: run {
            log("Connect skipped: device no longer listed")
            return
        }
        log("Connecting to selected device; identifier omitted")
        reconnectPolicy.suppress()
        connectDevice(device)
    }

    private fun canBeginConnection(): Boolean = !state.value.busy && !disconnecting && modules.none { it.working } &&
        !watchFace.working && !schedules.working && !activity.working && actionJob?.isActive != true &&
        !calibration.working && !alertsWorking && state.value.activeAction == null &&
        state.value.connection == SessionState.DISCONNECTED

    fun onForeground() {
        reconnectPolicy.enterForeground()
        phoneAlerts.refreshChime()
        ReminderAlarm.schedule(context)
        refreshBackgroundState()
        ensureBackgroundObservation()
        if (BluetoothPermissions.canConnect(context)) refreshKnownDevices()
        attemptRememberedConnection()
        nudgeCompanionBinding()
    }

    fun reconnectRemembered() {
        if (!BluetoothPermissions.canConnect(context)) return permissionDenied()
        if (adapter?.isEnabled != true) {
            report(context.getString(R.string.saved_watch_enable_bluetooth))
            return
        }
        reconnectPolicy.requestReconnect()
        backgroundRecovery.reset()
        restoreBackground("explicit reconnect")
        attemptRememberedConnection()
    }

    private fun attemptRememberedConnection() {
        if (!reconnectPolicy.isForeground) {
            backgroundRecovery.refresh()
            return
        }
        val saved = rememberedWatch ?: return
        val ready = canBeginConnection() && !state.value.scanning && BluetoothPermissions.canConnect(context) &&
            runCatching { adapter?.isEnabled == true }.getOrDefault(false)
        val claimed = reconnectPolicy.claimAttempt(saved.reconnectOnOpen, ready)
        if (!claimed) return
        try {
            val device = checkNotNull(adapter).getRemoteDevice(saved.address)
            log("Connecting to saved watch; identifier omitted")
            connectDevice(device)
        } catch (_: Exception) {
            report(context.getString(R.string.saved_watch_connect_failed))
        }
    }

    private fun backgroundRecoveryConditions(): BackgroundRecoveryConditions = BackgroundRecoveryConditions(
        target = rememberedWatch?.address,
        enabled = backgroundPolicy.enabled,
        reconnectEnabled = rememberedWatch?.reconnectOnOpen == true,
        associated = rememberedWatch?.let { saved ->
            runCatching { companionManager.associated(saved.address) }.getOrDefault(false)
        } == true,
        permission = BluetoothPermissions.canConnect(context),
        bluetoothOn = runCatching { adapter?.isEnabled == true }.getOrDefault(false),
        serviceBound = backgroundPolicy.serviceBound,
        present = backgroundPolicy.present,
        observing = observedAddress != null && observedAddress == rememberedWatch?.address,
        foreground = reconnectPolicy.isForeground,
        connection = state.value.connection,
        busy = !canBeginConnection() || state.value.scanning,
    )

    private fun connectForBackgroundRecovery(address: String, attempt: Int) {
        val current = backgroundRecoveryConditions()
        if (current.target != address || !current.canRecover || current.foreground || current.busy ||
            current.connection != SessionState.DISCONNECTED
        ) {
            return
        }
        try {
            log("Background reconnect attempt $attempt of ${BackgroundReconnectController.RETRY_DELAYS_MILLIS.size}")
            val device = checkNotNull(adapter).getRemoteDevice(address)
            connectDevice(device)
        } catch (_: Exception) {
            report(context.getString(R.string.saved_watch_connect_failed))
        }
    }

    internal fun restoreBackground(reason: String) {
        refreshBackgroundState()
        if (!backgroundRecoveryConditions().canObserve) {
            stopBackgroundObservation()
        } else {
            ensureBackgroundObservation()
        }
        refreshBackgroundState()
        log("Background registration recovery: $reason; identifiers omitted")
    }

    private fun loadActions(deviceKey: String) {
        val store = WatchActionStore(context, deviceKey)
        // First, while a watch that is new here still has no settings.
        store.adoptTitles(slotTitles)
        store.migrateLegacyProfileSwitches()
        store.removeUnavailableModules(modules.filter { it.action.number == 1 }.map { it.action }.toSet())
        actionStore = store
        mutableModuleTitles.value = store.titles()
        healthSteps.load(deviceKey)
        lostWatch.load(store, deviceKey)
        schedules.load(store, deviceKey)
        activity.load(store, deviceKey)
        if (copiedWatchKey != deviceKey) moduleDataGeneration++
        modules.filter { it.action.number == 1 }.forEach { store.migrateCopies(it.action, it.legacyMigration(store)) }
        reconcileCopies(store, deviceKey)
        mutableState.update {
            it.copy(
                assignments = store.assignments(),
                hasSelectedWatch = true,
                selectedWatchAddress = deviceKey,
                moduleEnablement = store.moduleEnablement(),
            )
        }
        modules.forEach { it.load(store.forModule(it.action)) }
        watchFace.load(store)
        loadProfiles(store)
        mutableBatteryHistory.value = history.battery(deviceKey)
        mutableLinkHistory.value = history.links(deviceKey)
        mutableState.update { it.copy(readySince = null, lastSeen = history.lastSeen(deviceKey)) }
    }

    /** The watch became ready or stopped being so: kept for "connected since" and "last seen". */
    private fun readyChanged(address: String, ready: Boolean) {
        val now = System.currentTimeMillis()
        history.saveLastSeen(address, now)
        if (ready) recordLink(address, LinkEvent(now, ready = true))
        mutableState.update { it.copy(readySince = now.takeIf { ready }, lastSeen = now) }
    }

    private fun recordLink(address: String, event: LinkEvent) {
        val links = linkHistory.value.with(event)
        mutableLinkHistory.value = links
        history.saveLinks(address, links)
    }

    /** The day the shown watch's battery was replaced, set by hand; null when it is not known. */
    fun setBatteryReplaced(atMillis: Long?) {
        val address = state.value.selectedWatchAddress ?: return
        val readings = batteryHistory.value.copy(replacedAtMillis = atMillis)
        mutableBatteryHistory.value = readings
        history.saveBattery(address, readings)
    }

    /** Address of this slot's connected or remembered watch, for keeping two slots off the same watch. */
    val currentAddress: String? get() = if (session !=
        null
    ) {
        state.value.selectedWatchAddress
    } else {
        rememberedWatch?.address
    }

    /**
     * Whether [address] is the watch this slot reconnects to. Unlike [currentAddress] also after a failed or
     * cancelled connection to another watch, which leaves that one selected.
     */
    internal fun remembers(address: String): Boolean = rememberedWatch?.address.equals(address, ignoreCase = true)

    private fun connectDevice(device: BluetoothDevice) {
        if (addressInUseElsewhere(device.address)) {
            report(context.getString(R.string.multi_watch_in_use))
            log("Connect skipped: this watch is already used by another watch slot")
            return
        }
        stopScan()
        var owner: WatchSession? = null
        var lostWhileReady = false
        val transport = AndroidWatchTransport(
            context,
            device,
            onEvent = { event ->
                owner?.takeIf { it === session }?.onEvent(event)
                watchReports.update { it + 1 }
            },
            onDisconnected = { reason, status ->
                owner?.takeIf { it === session }?.let {
                    // Only a link loss reported by Bluetooth can mean "left behind"; app-side closes never do.
                    phoneAlerts.disconnected()
                    if (lostWhileReady) {
                        linkDrops.dropped(SystemClock.elapsedRealtime())
                        recordLink(device.address, LinkEvent(System.currentTimeMillis(), ready = false, status))
                    }
                    it.disconnect()
                    modulesDisconnected()
                    log("Disconnected: $reason")
                    report(reason)
                }
            },
            log = ::log,
            awaited = { reconnectPolicy.isForeground },
            // Looked at before the pending write fails: its error handling ends the session ahead of onDisconnected.
            onLinkLost = { lostWhileReady = state.value.connection == SessionState.READY },
        )
        val newSession = WatchSession(transport, ::log, metadataCache, device.address)
        owner = newSession
        newSession.onAlarmEvent = { code ->
            log("Watch alarm event: $code")
            // Also here, because the phone alarm's start is only seen with notification access.
            if (session === newSession && code == WATCH_ALARM_RINGING) phoneAlarmStarted()
            // The watch is done with this alarm, so the next one gets its vibration back at once.
            if (session === newSession && code == WATCH_ALARM_FINISHED) alarmMuteJob?.cancel()
            if (session === newSession && schedules.state.value.followWatchAlarm) {
                when (code) {
                    WATCH_ALARM_SNOOZED -> PhoneAlarm.snooze(context)
                    WATCH_ALARM_STOPPED -> PhoneAlarm.dismiss(context)
                }
            }
        }
        newSession.onStepsEvent = { steps ->
            // Only counted steps show that the watch is on a wrist; the same count again does not.
            if (session === newSession && steps > (lastSteps ?: steps)) {
                moved()
                lastStepRiseAt = SystemClock.elapsedRealtime()
            }
            lastSteps = steps
        }
        newSession.onBatteryChanged = { battery ->
            if (session === newSession) {
                mutableState.update { it.copy(battery = battery) }
                if (state.value.connection == SessionState.READY) phoneAlerts.watchBatteryReported(slot, battery)
                val readings = batteryHistory.value.with(battery, System.currentTimeMillis())
                if (readings != batteryHistory.value) {
                    mutableBatteryHistory.value = readings
                    history.saveBattery(device.address, readings)
                }
            }
        }
        loadActions(device.address)
        modules.forEach { it.bind(newSession) }
        rebuildFeatures()
        watchFace.bind(newSession)
        schedules.bind(newSession)
        activity.bind(newSession)
        diagnosticCommands = emptyMap()
        mutableState.update {
            it.copy(
                buttonExploration = ButtonExploration(),
            )
        }
        newSession.onButtonEvent = { event ->
            if (session === newSession && findJob?.isActive == true) {
                // Found: this press only ends the search and runs no action.
                moved()
                findHeldButton = event.buttonId.takeIf { event.gesture in HOLD_GESTURES }
                stopFindWatch()
            } else if (session === newSession && findHeldButton == event.buttonId && event.gesture in HOLD_ENDINGS) {
                // The rest of the hold that ended the search: ultra long and release.
                if (event.gesture == WatchGesture.LONG_PRESS_RELEASE) findHeldButton = null
            } else if (session === newSession) {
                findHeldButton = null
                moved()
                val timestamp = Instant.now().toEpochMilli()
                mutableState.update { it.copy(buttonExploration = it.buttonExploration.record(event, timestamp)) }
                press(event)
            }
        }
        session = newSession
        stateJob?.cancel()
        var wasReady = false
        stateJob = runtimeScope.launch {
            newSession.state.collect { connection ->
                if (session !== newSession) return@collect
                if (connection == SessionState.DISCONNECTED) modulesDisconnected()
                val ready = connection == SessionState.READY
                if (ready != wasReady) {
                    wasReady = ready
                    readyChanged(device.address, ready)
                }
                mutableState.update {
                    it.copy(
                        connection = connection,
                        battery = newSession.battery,
                        reportsBatteryPercent = newSession.hasCommand(WatchCommand.BATTERY),
                        commandCount = newSession.commands.size,
                        canVibrate = connection == SessionState.READY &&
                            DiagnosticFeature.VIBRATION in newSession.compatibility?.availableCommands.orEmpty(),
                        canStop = connection == SessionState.READY &&
                            DiagnosticFeature.STOP_VIBRATION in newSession.compatibility?.availableCommands.orEmpty(),
                        compatibility = newSession.compatibility,
                        usedCachedCommands = newSession.usedCachedCommands,
                        phoneOutOfRangeSupported = if (connection == SessionState.READY) {
                            newSession.hasCommand(WatchCommand.ALERT_ASSIGN) && newSession.disconnectAlertSupported
                        } else {
                            null
                        },
                    )
                }
                backgroundRecovery.refresh()
            }
        }
        perform {
            newSession.connect()
            // A freshly paired watch keeps all hands spinning until it is told setup is done. Do that once per watch.
            val onboarded = context.getSharedPreferences("onboarded", Context.MODE_PRIVATE)
            // A failed write here does not end the connection. A cancelled one does (Disconnect during these writes):
            // going on would save the watch for reconnecting again.
            if (transport.pairedNow || !onboarded.getBoolean(device.address, false)) {
                try {
                    finishWatchSetup(newSession)
                    onboarded.edit().putBoolean(device.address, true).apply()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Not marked as done, so the next connection tries again.
                }
            }
            try {
                writeVibratorConfig(newSession)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                log("Vibration strength not written: ${error.message}")
            }
            try {
                writeAlertAssign(newSession)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                log("Alert slots not written: ${error.message}")
            }
            lostWatch.ready()
            phoneAlerts.ready()
            // The Apex reports its battery before the watch is ready; the warning waits for the ready state.
            runtimeScope.launch {
                withTimeoutOrNull(BATTERY_ALERT_WAIT_MILLIS) { state.first { it.connection == SessionState.READY } }
                if (session === newSession) phoneAlerts.watchBatteryReported(slot, newSession.battery)
            }
            schedules.ready()
            activity.ready()
            calibration.bind(newSession, newSession.dialCapabilities)
            watchFace.ready()
            reconnectPolicy.suppress()
            diagnosticCommands = newSession.commands.toMap()
            val saved = RememberedWatch(device.address)
            if (rememberedWatch?.address != saved.address) {
                stopBackgroundObservation()
                backgroundPolicy.resetPresence()
            }
            try {
                rememberedWatchStore.save(saved, runCatching { device.name }.getOrNull())
                rememberedWatch = saved
                log("Watch selection saved; reconnect on app foreground enabled; identifier omitted")
            } catch (_: Exception) {
                rememberedWatch = null
                report(context.getString(R.string.saved_watches_save_failed))
            }
            refreshSavedWatches()
            refreshBackgroundState()
            ensureBackgroundObservation()
            nudgeCompanionBinding()
            if (!reconnectPolicy.isForeground && !canRetainBackgroundConnection()) {
                runtimeScope.launch {
                    disconnectSession("setup finished while the app was closed; ${backgroundBlocker()}")
                }
            }
        }
        connectionSetupJob = actionJob
    }

    fun forgetRememberedWatch() {
        rememberedWatch?.let { forgetSavedWatch(it.address) }
    }

    /** Renaming only changes the local label, so it is allowed while connected. */
    fun renameSavedWatch(address: String, name: String): Boolean {
        if (state.value.busy) return false
        return try {
            rememberedWatchStore.rename(address, name)
            refreshSavedWatches()
            true
        } catch (_: Exception) {
            report(context.getString(R.string.saved_watches_save_failed))
            false
        }
    }

    fun selectSavedWatch(address: String): Boolean {
        if (!canBeginConnection()) return false
        val target = try {
            rememberedWatchStore.select(address)
        } catch (_: Exception) {
            report(context.getString(R.string.saved_watches_save_failed))
            return false
        }
        reconnectPolicy.suppress()
        stopBackgroundObservation()
        backgroundPolicy.resetPresence()
        stopScan()
        stateJob?.cancel()
        session = null
        modulesDisconnected()
        rememberedWatch = target
        diagnosticCommands = emptyMap()
        try {
            loadActions(target.address)
        } catch (_: Exception) {
            clearSelectedWatch()
            refreshSavedWatches()
            refreshBackgroundState()
            report(context.getString(R.string.saved_watches_load_failed))
            return false
        }
        mutableState.update {
            it.copy(
                battery = WatchBattery(), reportsBatteryPercent = false, commandCount = 0,
                compatibility = null, canVibrate = false, canStop = false, usedCachedCommands = false,
                phoneOutOfRangeSupported = null,
                buttonExploration = ButtonExploration(), message = null,
            )
        }
        refreshSavedWatches()
        refreshBackgroundState()
        log("Saved watch selected locally; reconnect paused; identifier omitted")
        return true
    }

    fun forgetSavedWatch(address: String): Boolean {
        if (!canBeginConnection()) return false
        val isTarget = rememberedWatch?.address == address
        val isLoaded = state.value.selectedWatchAddress == address
        try {
            rememberedWatchStore.forget(address)
        } catch (_: Exception) {
            report(context.getString(R.string.saved_watches_save_failed))
            return false
        }
        if (isTarget) {
            reconnectPolicy.suppress()
            stopBackgroundObservation()
            backgroundPolicy.resetPresence()
            rememberedWatch = null
        }
        if (isLoaded) clearSelectedWatch()
        refreshSavedWatches()
        refreshBackgroundState()
        log("Saved watch forgotten; pairing and per-watch data unchanged; identifier omitted")
        return true
    }

    private fun refreshSavedWatches() {
        mutableState.update {
            it.copy(
                savedWatches = rememberedWatchStore.watches(),
                hasRememberedWatch = rememberedWatch != null,
                reconnectOnOpen = rememberedWatch?.reconnectOnOpen == true,
            )
        }
    }

    private fun clearSelectedWatch() {
        stopScan()
        stateJob?.cancel()
        session = null
        modulesDisconnected()
        diagnosticCommands = emptyMap()
        actionStore = null
        mutableModuleTitles.value = emptyMap()
        healthSteps.load(null)
        lostWatch.load(null)
        schedules.load(null, null)
        activity.load(null, null)
        copiedScopes.values.forEach { it.cancel() }
        copiedScopes.clear()
        copiedWatchKey = null
        moduleDataGeneration++
        modules = modules.filter { it.action.number == 1 }
        rebuildFeatures()
        modules.forEach { it.load(null) }
        watchFace.load(null)
        mutableState.update {
            it.copy(
                hasRememberedWatch = false,
                reconnectOnOpen = false,
                hasSelectedWatch = false,
                selectedWatchAddress = null,
                battery = WatchBattery(), reportsBatteryPercent = false, commandCount = 0,
                compatibility = null, canVibrate = false, canStop = false, usedCachedCommands = false,
                phoneOutOfRangeSupported = null,
                buttonExploration = ButtonExploration(),
                assignments = emptyList(),
                moduleEnablement = ModuleEnablement(),
                readySince = null,
                lastSeen = null,
            )
        }
        mutableBatteryHistory.value = BatteryHistory()
        mutableLinkHistory.value = LinkHistory()
    }

    fun vibrate() = perform { checkNotNull(session).vibrate() }

    private var findJob: Job? = null

    // A pusher held to end Find watch goes on to send ultra long and release; those run no action either.
    private var findHeldButton: Int? = null
    private val mutableFindingWatch = MutableStateFlow(false)

    /** Find watch is running: the watch vibrates until a pusher is pressed, it is stopped here or time is up. */
    val findingWatch = mutableFindingWatch.asStateFlow()

    fun findWatch() {
        val target = session ?: return
        if (findJob?.isActive == true || !connected) return
        log("Find watch started")
        mutableFindingWatch.value = true
        findJob = runtimeScope.launch {
            try {
                withTimeoutOrNull(FIND_WATCH_MILLIS) {
                    while (session === target && connected) {
                        val sent = sendWatchPattern(target, FIND_WATCH_PATTERN, { session === target }, failed = {})
                        if (!sent) {
                            log("Find watch: the watch did not accept the vibration")
                            if (session === target) {
                                session?.disconnect()
                                modulesDisconnected()
                            }
                            break
                        }
                        delay(FIND_WATCH_PAUSE_MILLIS)
                    }
                }
            } finally {
                mutableFindingWatch.value = false
                withContext(NonCancellable) {
                    if (session === target && connected && target.hasCommand(WatchCommand.VIBRATOR_END)) {
                        runCatching { target.send(WatchCommand.VIBRATOR_END, WatchProtocol::stopVibration) }
                    }
                }
                log("Find watch ended")
            }
        }
    }

    fun stopFindWatch() {
        findJob?.cancel()
    }

    /** Sets the watch clock to the phone's time now, in any watch face mode. */
    fun syncTime() = perform {
        val target = checkNotNull(session)
        check(target.hasCommand(WatchCommand.DATETIME))
        val utcOffset = target.dialCapabilities.utcOffset
        val fields = DialClock.fields(java.time.Instant.now(), java.time.ZoneId.systemDefault(), utcOffset)
        target.send(WatchCommand.DATETIME) { WatchProtocol.clockTime(it, fields, utcOffset) }
        report(context.getString(R.string.sync_time_done))
    }

    /** Ends the setup mode (all hands spinning after pairing) and sets the watch clock. */
    fun finishSetup() = perform {
        val ok = runCatching { finishWatchSetup(checkNotNull(session)) }.isSuccess
        report(context.getString(if (ok) R.string.finish_setup_done else R.string.finish_setup_failed))
    }

    private suspend fun finishWatchSetup(target: WatchSession) {
        if (target.hasCommand(WatchCommand.ONBOARDING_DONE)) {
            target.send(WatchCommand.ONBOARDING_DONE, WatchProtocol::onboardingDone)
            log("Watch setup mode ended (onboarding_done)")
        }
        if (target.hasCommand(WatchCommand.DATETIME)) {
            val utcOffset = target.dialCapabilities.utcOffset
            val fields = DialClock.fields(java.time.Instant.now(), java.time.ZoneId.systemDefault(), utcOffset)
            target.send(WatchCommand.DATETIME) { WatchProtocol.clockTime(it, fields, utcOffset) }
        }
    }

    /** The app-managed quiet hours of this watch are on now. */
    private fun watchQuietActive(): Boolean {
        val schedule = schedules.state.value
        val quiet = schedule.quietHours
        if (!quiet.enabled || !schedule.manages(ManagedSchedule.QUIET_HOURS)) return false
        val now = java.time.LocalTime.now().let { it.hour * 60 + it.minute }
        return if (quiet.startMinute < quiet.endMinute) {
            now in quiet.startMinute until quiet.endMinute
        } else {
            now >= quiet.startMinute || now < quiet.endMinute
        }
    }

    private fun phoneDndActive(): Boolean =
        context.getSystemService(NotificationManager::class.java).currentInterruptionFilter !=
            NotificationManager.INTERRUPTION_FILTER_ALL

    private var automationShow: Job? = null

    // "Stronger vibrations" for this app's pulses and, once chosen, the watch's own alert slots.
    private val vibrationPreferences = context.getSharedPreferences("vibration", Context.MODE_PRIVATE)
    private val mutableStrongerVibrations = MutableStateFlow(vibrationPreferences.getBoolean("stronger", false))
    val strongerVibrations = mutableStrongerVibrations.asStateFlow()

    fun setStrongerVibrations(stronger: Boolean) {
        vibrationPreferences.edit().putBoolean("stronger", stronger).putBoolean("configured", true).apply()
        WatchProtocol.strongerVibrations = stronger
        strongerVibrationsChanged(stronger)
        // One setting for all watches: the other slots show it and write it to their watch as well.
        otherRuntimes().forEach { it.strongerVibrationsChanged(stronger) }
    }

    private fun strongerVibrationsChanged(stronger: Boolean) {
        mutableStrongerVibrations.value = stronger
        val target = session ?: return
        if (state.value.connection == SessionState.READY) perform { writeVibratorConfig(target) }
    }

    /**
     * The watch's own alerts get their vibration slots ([WatchProtocol.alertAssign]) on every connection, but only
     * while this app manages alarms (or mirrors the phone's), get moving or the step goal, or the phone-out-of-range
     * alert is on. Otherwise
     * the official app's assignment is left alone.
     */
    private suspend fun writeAlertAssign(target: WatchSession, force: Boolean = false) {
        if (!target.hasCommand(WatchCommand.ALERT_ASSIGN)) return
        val alerts = phoneAlerts.settings.value
        val wanted = alerts.phoneOutOfRange && target.disconnectAlertSupported
        val now = SystemClock.elapsedRealtime()
        val paused = wanted && linkDrops.paused(now)
        val schedule = schedules.state.value
        // A mirrored phone alarm rings on the watch too, so it needs its slot like the app's own alarms.
        val managesAlerts = schedule.manages(ManagedSchedule.ALARMS) || schedule.manages(ManagedSchedule.REMINDER) ||
            schedule.mirrorPhoneAlarm || activity.state.value.managed
        if (!force && !wanted && !managesAlerts) return
        // The alarm's slot stays away while the watch's copy of the phone alarm is muted (muteWatchAlarm).
        val alarm = SystemClock.elapsedRealtime() >= alarmMutedUntil
        target.send(WatchCommand.ALERT_ASSIGN) {
            WatchProtocol.alertAssign(it, wanted && !paused, alarm, alerts.alertSlots)
        }
        outOfRangePaused(target, paused, linkDrops.remainingMillis(now))
    }

    private val linkDrops = LinkDropGuard()
    private var outOfRangeResumeJob: Job? = null

    // Counts what the watch reports. A report wakes the phone, so a pause is looked at again with each one.
    private val watchReports = MutableStateFlow(0)

    /** A paused phone-out-of-range alert comes back by itself once the connection has stayed up long enough. */
    private fun outOfRangePaused(target: WatchSession, paused: Boolean, remainingMillis: Long) {
        if (paused && !state.value.phoneOutOfRangePaused) {
            log("Phone out of range paused: the connection keeps dropping")
        }
        mutableState.update { it.copy(phoneOutOfRangePaused = paused) }
        outOfRangeResumeJob?.cancel()
        if (!paused) return
        val waitMillis = remainingMillis + OUT_OF_RANGE_RESUME_MARGIN_MILLIS
        outOfRangeResumeJob = runtimeScope.launch {
            outOfRangeWait(target, waitMillis)
            if (session === target && state.value.connection == SessionState.READY) {
                runCatching { writeAlertAssign(target, force = true) }
                    .onSuccess { log("Phone out of range resumed") }
                    .onFailure { log("Alert slots not written: ${it.message}") }
            }
        }
    }

    /**
     * The rest of a pause, with an alarm for its end because a sleeping phone pauses coroutine delays. It also ends
     * with the connection (the next one writes the slots anyway) and, should the alarm be late, when the watch
     * reports something after the time is up.
     */
    private suspend fun outOfRangeWait(target: WatchSession, waitMillis: Long) {
        merge(
            combine(target.state, watchReports) { connection, _ ->
                connection != SessionState.READY || !linkDrops.paused(SystemClock.elapsedRealtime())
            },
            flow {
                WakeAlarm.awaitEnd(context, SystemClock.elapsedRealtime() + waitMillis, waitMillis)
                emit(true)
            },
        ).first { it }
    }

    /** Written only after the user chose a strength, so the official app's setting is never overwritten unasked. */
    private suspend fun writeVibratorConfig(target: WatchSession) {
        if (!vibrationPreferences.getBoolean("configured", false)) return
        if (!target.hasCommand(WatchCommand.VIBRATOR_CONFIG)) return
        val stronger = vibrationPreferences.getBoolean("stronger", false)
        repeat(VIBRATOR_SLOTS) { slot ->
            target.send(WatchCommand.VIBRATOR_CONFIG) { WatchProtocol.vibratorConfigs(it, stronger)[slot] }
        }
    }

    // User-given titles for actions and their copies, e.g. several webhooks. Kept with the watch's actions.

    fun setModuleTitle(action: WatchAction, title: String) {
        val store = actionStore ?: return
        val clean = title.replace('\n', ' ').take(MAX_TITLE_LENGTH)
        store.saveTitle(action, clean)
        mutableModuleTitles.value =
            if (clean.isBlank()) moduleTitles.value - action.name else moduleTitles.value + (action.name to clean)
    }

    fun automationLog(message: String) = log(message)

    /** Requests from other apps (Tasker & co.), already authorised and validated by AutomationReceiver. */
    fun automation(request: AutomationRequest) {
        val name = request.kind.name
        if (state.value.connection != SessionState.READY) {
            log("Automation $name skipped: watch not ready")
            return
        }
        when (request) {
            is AutomationRequest.Vibrate -> perform {
                checkNotNull(session).send(WatchCommand.VIBRATOR_START) {
                    WatchProtocol.feedbackVibrations(it, request.pulses)
                }
            }

            // A save takes the setting over and replaces what the watch has, so only one this app already manages is
            // changed for another app.
            is AutomationRequest.WatchDnd -> {
                if (!schedules.state.value.manages(ManagedSchedule.QUIET_HOURS)) {
                    log("Automation $name refused: this app does not manage the watch's quiet hours")
                    return
                }
                val value = request.applyTo(schedules.state.value.quietHours)
                if (!value.valid || !schedules.saveQuietHours(value)) log("Automation $name not applied")
            }

            is AutomationRequest.Alarm -> {
                val schedule = schedules.state.value
                if (!schedule.alarmsConfigured || !schedule.manages(ManagedSchedule.ALARMS)) {
                    log("Automation $name refused: this app does not manage the watch's alarms")
                    return
                }
                if (!schedules.saveAlarms(request.applyTo(schedule.alarms))) {
                    log("Automation $name not applied")
                }
            }

            is AutomationRequest.Show -> showAutomation(request)
        }
    }

    private fun showAutomation(request: AutomationRequest.Show) {
        val previous = automationShow
        automationShow = runtimeScope.launch {
            previous?.cancelAndJoin()
            val now = LocalTime.now()
            val time = clockHands(now.hour, now.minute)
            fun subdial(value: Int?): HandAngles {
                val degrees = (value ?: 0) * FULL_TURN / PERCENT % FULL_TURN
                return HandAngles(degrees, degrees)
            }
            val hands = listOf(
                HandAngles(
                    request.mainHour?.let { it * DEGREES_PER_MARK } ?: time.hour,
                    request.mainMinute?.let { it * DEGREES_PER_MARK } ?: time.minute,
                ),
                subdial(request.value1),
                subdial(request.value2),
            ).take(request.faces)
            var shown = false
            try {
                shown = watchFace.showTemporaryHands(hands, WatchAction.AUTOMATION)
                if (!shown) {
                    log("Automation Show not displayed: temporary displays off, dial locked or watch busy")
                    return@launch
                }
                watchFace.keepTemporaryDisplayAwake(WatchAction.AUTOMATION, request.seconds)
                delay(request.seconds * MILLIS_PER_SECOND)
            } finally {
                if (shown) withContext(NonCancellable) { watchFace.restore(WatchAction.AUTOMATION) }
            }
        }
    }

    fun stopVibration() = perform { checkNotNull(session).stopVibration() }

    fun saveModuleConfiguration(
        action: WatchAction,
        trigger: ActionTrigger?,
        previous: ActionTrigger?,
        enabled: Boolean,
        configuration: ModuleConfiguration = ModuleConfiguration {},
        mirror: Boolean? = null,
    ): Boolean {
        val module = modules.singleOrNull { it.action == action } ?: return false
        val active = state.value.activeAction
        val disablingActive = active == action && !enabled
        val store = actionStore ?: return false
        if ((active != null && !disablingActive) || state.value.busy || disconnecting) return false
        if (assignmentConflict(state.value.assignments, action, previous, trigger)) {
            report(context.getString(R.string.assignment_conflict))
            return false
        }
        val assignments = updateActionAssignment(state.value.assignments, action, previous, trigger)
        val enablement = state.value.moduleEnablement.withEnabled(action, enabled)
        store.saveModuleConfiguration(assignments, enablement, configuration, action)
        // Before the buttons change: the sync that follows must already know whether the action is mirrored.
        val mirrorChanged = mirror != null && (action in mirrored.value) != mirror
        if (mirrorChanged) {
            mutableMirrored.value = if (mirror == true) mirrored.value + action else mirrored.value - action
            store.saveMirroredActions(mirrored.value)
        }
        mutableState.update { it.copy(assignments = assignments, moduleEnablement = enablement, message = null) }
        unsavedInstances -= action
        if (!enabled) module.deactivate()
        if (mirrorChanged && mirror == false) unmirror(action, store)
        if (mirrorChanged) syncActiveProfiles(state.value.assignments)
        return true
    }

    /** No longer mirrored: [action] stays only in the profiles its pushers use now. */
    private fun unmirror(action: WatchAction, store: WatchActionStore) {
        if (store === profileStore) {
            val buttons = state.value.assignments.filter { it.action == action }.map { it.trigger.button }
            mutableProfiles.value = profiles.value.map { profile ->
                if (buttons.any { activeProfiles.value.of(it) == profile.name }) {
                    profile
                } else {
                    profile.copy(assignments = profile.assignments.filterNot { it.action == action })
                }
            }
            persistProfiles()
        }
    }

    fun removeAssignment(trigger: ActionTrigger) {
        if (state.value.activeAction != null || state.value.busy || disconnecting) return
        val assignments = state.value.assignments.filterNot { it.trigger == trigger }
        actionStore?.saveAssignments(assignments)
        mutableState.update { it.copy(assignments = assignments) }
    }

    /** Runs an action as if its gesture had been pressed on the watch ("Test now"). */
    fun testAction(action: WatchAction) {
        val assignment = state.value.assignments.firstOrNull { it.action == action } ?: return
        log("Testing action ${action.name} with its saved gesture")
        press(WatchButtonEvent(assignment.trigger.button.wireId, assignment.trigger.gesture.wireId))
    }

    /** Runs the actions of a press: at once, or as soon as the alert that has the watch is over. */
    private fun press(event: WatchButtonEvent) {
        val current = state.value
        val actions = current.assignments.filter { it.trigger.matches(event) }.map { it.action }
            .filter(current.moduleEnablement::isEnabled)
        presses.offer(event, actions)?.let { wait -> AlertWakeLock.during(context, "Press") { listOf(wait) } }
    }

    private fun handleActionEvent(event: WatchButtonEvent) {
        if (disconnecting || state.value.connection != SessionState.READY) return
        val activeAction = state.value.activeAction
        // Read before dispatching: an action that switches profiles changes the buttons for the actions after it.
        val assignments = state.value.assignments
        features?.dispatchButtonEvent(event, activeAction) { feature, received ->
            val assignment = assignments.firstOrNull { it.trigger.matches(received) }
            modules.single { it.action == feature.action }.onEvent(received, assignment)
        }
    }

    fun clearButtonObservations() {
        mutableState.update { it.copy(buttonExploration = ButtonExploration()) }
        log("Button observations cleared locally; watch settings unchanged")
    }

    fun clearMetadataCache() {
        if (state.value.connection != SessionState.DISCONNECTED || state.value.busy || state.value.scanning) return
        perform {
            metadataCache.clear()
            log("Cached watch metadata cleared; next connection will rediscover it")
        }
    }

    fun prepareDiagnosticExport() {
        diagnosticSnapshot = diagnosticText()
        mutableState.update { it.copy(exporting = true, exportMessage = null) }
    }

    fun cancelDiagnosticExport() {
        diagnosticSnapshot = null
        mutableState.update { it.copy(exporting = false) }
    }

    fun diagnosticExportFailed(error: Exception? = null) {
        diagnosticSnapshot = null
        mutableState.update { it.copy(exporting = false, exportMessage = context.getString(R.string.save_failed)) }
        log(context.getString(R.string.save_failed))
        error?.let { log("Diagnostic export failure: ${it.javaClass.simpleName}; destination omitted") }
    }

    fun saveDiagnostics(destination: Uri) {
        val snapshot = diagnosticSnapshot ?: return diagnosticExportFailed()
        diagnosticSnapshot = null
        runtimeScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    writeDiagnosticText(snapshot) { context.contentResolver.openOutputStream(destination, "wt") }
                }
                mutableState.update {
                    it.copy(exporting = false, exportMessage = context.getString(R.string.save_succeeded))
                }
                log(context.getString(R.string.save_succeeded))
            } catch (cancelled: CancellationException) {
                mutableState.update { it.copy(exporting = false) }
                throw cancelled
            } catch (error: Exception) {
                diagnosticExportFailed(error)
            }
        }
    }

    private fun perform(action: suspend () -> Unit) {
        if (actionJob?.isActive == true || schedules.working || activity.working || calibration.working) return
        actionJob = runtimeScope.launch {
            mutableState.update { it.copy(busy = true, message = null) }
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                session?.disconnect()
                log("Operation failed: ${error::class.simpleName}: ${error.message}")
                report(error.message ?: context.getString(R.string.bluetooth_operation_failed))
            } finally {
                mutableState.update { it.copy(busy = false) }
                watchFace.requestSync()
                backgroundRecovery.refresh()
            }
        }
    }

    fun disconnect() {
        backgroundRecovery.reset()
        lostWatch.intentionalDisconnect()
        phoneAlerts.intentionalDisconnect()
        reconnectPolicy.suppress()
        stopBackgroundObservation()
        rememberedWatch?.let {
            val paused = it.copy(reconnectOnOpen = false)
            try {
                rememberedWatchStore.save(paused)
            } catch (_: Exception) {
                report(context.getString(R.string.saved_watches_save_failed))
            }
            rememberedWatch = paused
            mutableState.update { current -> current.copy(reconnectOnOpen = false) }
            refreshBackgroundState()
        }
        disconnectSession("requested in the app")
    }

    private fun disconnectSession(reason: String) {
        if (disconnecting) return
        disconnecting = true
        log("Disconnecting: $reason")
        schedules.disconnected()
        activity.disconnected()
        notifications.cancelPending()
        stopScan()
        actionJob?.cancel()
        mutableState.update { it.copy(busy = true) }
        modules.forEach { it.deactivate() }
        runtimeScope.launch {
            try {
                calibration.cleanup()
                for (module in modules) module.cleanup()
                // Hands still shown for a notification, a reminder or an automation go back before the link closes.
                watchFace.cleanup()
            } finally {
                session?.disconnect()
                modulesDisconnected()
                disconnecting = false
                mutableState.update { it.copy(busy = false) }
                log("Connection cleanup completed; recovery follows saved pause and presence policy")
            }
            attemptRememberedConnection()
        }
    }
    fun stopForBackground() {
        lostWatch.cancelPending()
        reconnectPolicy.leaveForeground()
        stopScan()
        refreshBackgroundState()
        if (canRetainBackgroundConnection()) {
            log(
                if (backgroundPolicy.canKeepConnection) {
                    "UI closed; companion service retains watch button handling"
                } else {
                    "UI closed; retaining existing watch connection while companion presence is pending"
                },
            )
            return
        }
        val settingUp = state.value.connection in SETUP_STATES || connectionSetupJob?.isActive == true
        if (settingUp && session != null && !disconnecting) {
            // The first connection reads the whole command map (about a minute on an Apex). Leaving the app or the
            // screen turning off would otherwise throw that away; finish it, save the cache, then disconnect. The
            // writes after it and saving the watch belong to the setup as well.
            log("UI closed during connection setup; finishing setup in the background")
            return
        }
        if (state.value.scanning || state.value.connection != SessionState.DISCONNECTED ||
            state.value.busy
        ) {
            disconnectSession("app closed; ${backgroundBlocker()}")
        }
    }

    private fun canRetainBackgroundConnection(): Boolean =
        rememberedWatch?.reconnectOnOpen == true && BluetoothPermissions.canConnect(context) &&
            backgroundPolicy.shouldKeepConnection(
                sessionOpen = session != null && state.value.connection != SessionState.DISCONNECTED && !disconnecting,
            )

    /** Why the watch connection ends when the app leaves the screen; for the log. */
    private fun backgroundBlocker(): String = when {
        !companionManager.supported -> "this Android has no companion-device support"

        rememberedWatch == null -> "no saved watch"

        !backgroundPolicy.enabled -> "\"Keep connected in the background\" is off"

        !backgroundPolicy.associated ->
            "Android's background permission (companion association) for this watch is missing"

        rememberedWatch?.reconnectOnOpen != true -> "reconnect is paused"

        !BluetoothPermissions.canConnect(context) -> "Bluetooth permission missing"

        else -> "no open connection to keep"
    }

    fun backgroundAssociationRequest(): AssociationRequest? {
        if (!companionManager.supported || rememberedWatch == null) {
            report(context.getString(R.string.background_setup_unavailable))
            return null
        }
        return companionManager.request(checkNotNull(rememberedWatch).address)
    }

    /**
     * True once per watch, right after it connects with background use on but without Android's companion
     * association, so the consent dialog appears without the user having to find the setting.
     */
    fun takeCompanionOffer(): Boolean {
        val address = rememberedWatch?.address ?: return false
        val current = state.value
        val eligible = current.connection == SessionState.READY && current.backgroundEnabled &&
            current.backgroundSupported && !current.backgroundAssociated
        if (!eligible || backgroundPreferences.companionOffered(address)) return false
        backgroundPreferences.markCompanionOffered(address)
        refreshBackgroundState()
        return true
    }

    fun enableBackgroundIfAssociated(): Boolean {
        refreshBackgroundState()
        if (!backgroundPolicy.associated) return false
        setBackgroundEnabled(true)
        return state.value.backgroundEnabled
    }

    fun completeBackgroundSetup() {
        if (!enableBackgroundIfAssociated()) backgroundSetupFailed("Android reports no association for this watch")
    }

    /** [reason] goes to the log only: Android's own wording or an exception name, never an identifier. */
    fun backgroundSetupFailed(reason: String) {
        log("Background setup failed: $reason")
        report(context.getString(R.string.background_setup_failed))
    }

    fun setBackgroundEnabled(enabled: Boolean) {
        refreshBackgroundState()
        if (enabled && (!companionManager.supported || !backgroundPolicy.associated)) {
            report(context.getString(R.string.background_setup_unavailable))
            return
        }
        backgroundPolicy.enabled = enabled
        try {
            backgroundPreferences.save(enabled)
        } catch (_: Exception) {
            if (enabled) {
                backgroundPolicy.enabled = false
            } else {
                stopBackgroundObservation()
            }
            refreshBackgroundState()
            if (!reconnectPolicy.isForeground) disconnectSession("background setting could not be saved")
            report(context.getString(R.string.background_save_failed))
            return
        }
        backgroundEnabledChanged(enabled)
        // One setting for all watches: the other slots follow now, not only after a restart of the app.
        otherRuntimes().forEach {
            it.backgroundPolicy.enabled = enabled
            it.refreshBackgroundState()
            it.backgroundEnabledChanged(enabled)
        }
    }

    private fun backgroundEnabledChanged(enabled: Boolean) {
        if (enabled) ensureBackgroundObservation() else stopBackgroundObservation()
        refreshBackgroundState()
        if (enabled) nudgeCompanionBinding()
        if (!enabled && !reconnectPolicy.isForeground) disconnectSession("background connection turned off")
    }

    private fun refreshBackgroundState() {
        backgroundPolicy.associated = rememberedWatch?.let {
            runCatching { companionManager.associated(it.address) }.getOrDefault(false)
        } ?: false
        if (!backgroundPolicy.associated || !BluetoothPermissions.canConnect(context)) {
            stopBackgroundObservation()
        }
        mutableState.update {
            it.copy(
                backgroundSupported = companionManager.supported,
                backgroundEnabled = backgroundPolicy.enabled,
                backgroundAssociated = backgroundPolicy.associated,
                backgroundReady = backgroundPolicy.canKeepConnection && rememberedWatch?.reconnectOnOpen == true &&
                    observedAddress == rememberedWatch?.address,
                backgroundObserving = observedAddress != null,
                companionOffered = rememberedWatch?.address?.let(backgroundPreferences::companionOffered) == true,
            )
        }
        backgroundRecovery.refresh()
    }

    private fun ensureBackgroundObservation() {
        val saved = rememberedWatch ?: return
        if (!backgroundPolicy.enabled || !backgroundPolicy.associated || !saved.reconnectOnOpen ||
            !BluetoothPermissions.canConnect(context)
        ) {
            return
        }
        if (observedAddress.equals(saved.address, ignoreCase = true)) return
        try {
            companionManager.observe(saved.address, true)
            observedAddress = saved.address
            log("Companion presence observation enabled; identifier omitted")
            refreshBackgroundState()
        } catch (error: Exception) {
            observedAddress = null
            refreshBackgroundState()
            backgroundSetupFailed("presence observation not started: ${error.javaClass.simpleName}")
        }
    }

    /**
     * Android binds the companion service, which keeps this process out of the cached state (frozen, wake locks
     * ignored), only on a presence event. Approving while the official app already holds the link produces none.
     * Re-registering the observation while the watch is connected makes Android check presence again.
     */
    private fun nudgeCompanionBinding() {
        val saved = rememberedWatch ?: return
        if (!backgroundPolicy.enabled || !backgroundPolicy.associated || backgroundPolicy.serviceBound) return
        if (state.value.connection != SessionState.READY || !BluetoothPermissions.canConnect(context)) return
        val now = SystemClock.elapsedRealtime()
        if (lastBindingNudge != 0L && now - lastBindingNudge < BINDING_NUDGE_INTERVAL_MILLIS) return
        lastBindingNudge = now
        try {
            companionManager.observe(saved.address, false)
            companionManager.observe(saved.address, true)
            observedAddress = saved.address
            log("Asked Android to check watch presence again for background use")
        } catch (_: Exception) {
            observedAddress = null
        }
        refreshBackgroundState()
    }

    private fun stopBackgroundObservation() {
        val address = observedAddress ?: rememberedWatch?.address
        if (address != null && companionManager.supported &&
            runCatching { companionManager.associated(address) }.getOrDefault(false)
        ) {
            runCatching { companionManager.observe(address, false) }
                .onFailure {
                    log("Could not unregister companion observation; background actions remain disabled or paused")
                }
        }
        observedAddress = null
    }

    internal fun onCompanionBound() {
        backgroundPolicy.serviceBound = true
        if (!backgroundPolicy.enabled || rememberedWatch?.reconnectOnOpen != true) stopBackgroundObservation()
        refreshBackgroundState()
        ensureBackgroundObservation()
        refreshBackgroundState()
        log("Android bound the companion service")
    }

    internal fun onCompanionPresence(address: String, signal: PresenceSignal) {
        if (!rememberedWatch?.address.equals(address, ignoreCase = true)) return
        backgroundPolicy.onPresence(signal)
        refreshBackgroundState()
        log("Companion presence: $signal; identifier omitted")
        if (signal == PresenceSignal.BLE_APPEARED || signal == PresenceSignal.BT_CONNECTED) {
            attemptRememberedConnection()
        }
    }

    internal fun onCompanionUnbound() {
        backgroundPolicy.onUnbound()
        // Preserve Android's observation, but confirm registration again after a new binding/association.
        observedAddress = null
        refreshBackgroundState()
        log("Android unbound the companion service")
        if (!reconnectPolicy.isForeground && !canRetainBackgroundConnection()) {
            disconnectSession("Android unbound the companion service; ${backgroundBlocker()}")
        }
    }

    /** The message was seen (or its page left); it is not shown again. The log keeps it. */
    fun dismissMessage() = mutableState.update { if (it.message == null) it else it.copy(message = null) }

    private fun report(message: String) {
        mutableState.update { it.copy(message = message) }
        log(message)
    }

    private fun log(message: String) {
        if (diagnosticLog.add(message)) mutableLogRevision.update { it + 1 }
    }

    fun logSnapshot(): List<String> = diagnosticLog.snapshot()

    fun configureLog(value: DiagnosticLogSettings) {
        DiagnosticLogSettingsStore.configure(context, value)
        mutableLogRevision.update { it + 1 }
    }

    fun diagnosticText(): String = (
        logSnapshot() +
            listOf("Latest connected watch command map (${diagnosticCommands.size} commands):") +
            CommandDiagnostics.lines(diagnosticCommands)
        ).joinToString("\n")

    private companion object {
        const val PROFILE_PARTS_RETRY_MILLIS = 5_000L
        const val PROFILE_PARTS_RETRIES = 24

        val SETUP_STATES = setOf(
            SessionState.CONNECTING,
            SessionState.DISCOVERING_COMMANDS,
            SessionState.READING_IDENTIFICATION,
        )
        const val MAX_TITLE_LENGTH = 40
        const val VIBRATOR_SLOTS = 3
        const val FIND_WATCH_MILLIS = 120_000L
        const val FIND_WATCH_PAUSE_MILLIS = 600L
        const val REMINDER_HOLD_MILLIS = 10_000L
        const val BATTERY_ALERT_WAIT_MILLIS = 5_000L
        const val OUT_OF_RANGE_RESUME_MARGIN_MILLIS = 1_000L

        const val REMINDER_POLL_MILLIS = 500L
        const val CLOSE_POLL_MILLIS = 200L
        val FIND_WATCH_PATTERN = listOf(500, 200, 500, 200, 500)
        val HOLD_GESTURES = setOf(
            WatchGesture.LONG_PRESS,
            WatchGesture.DOUBLE_LONG_PRESS,
            WatchGesture.TRIPLE_LONG_PRESS,
            WatchGesture.QUADRUPLE_LONG_PRESS,
            WatchGesture.ULTRA_LONG_PRESS,
        )
        val HOLD_ENDINGS = setOf(WatchGesture.ULTRA_LONG_PRESS, WatchGesture.LONG_PRESS_RELEASE)
        const val WATCH_ALARM_RINGING = 0
        const val WATCH_ALARM_FINISHED = 5
        const val WATCH_ALARM_SNOOZED = 3
        const val WATCH_ALARM_STOPPED = 4
        const val PROFILE_CHECK_MILLIS = 5 * 60_000L
        const val FULL_TURN = 360
        const val PERCENT = 100
        const val DEGREES_PER_MARK = 6
        const val MILLIS_PER_SECOND = 1000L
        const val SCAN_DURATION_MILLIS = 15_000L
        const val CALIBRATION_INTERRUPTED = "interrupted"
        const val BINDING_NUDGE_INTERVAL_MILLIS = 60_000L
    }
}
