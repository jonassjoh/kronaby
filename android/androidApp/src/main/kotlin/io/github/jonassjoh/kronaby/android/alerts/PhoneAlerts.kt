package io.github.jonassjoh.kronaby.android.alerts

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.BatteryManager
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import io.github.jonassjoh.kronaby.android.R
import io.github.jonassjoh.kronaby.core.notifications.HandTarget
import io.github.jonassjoh.kronaby.core.protocol.AlertSlots
import io.github.jonassjoh.kronaby.core.protocol.BatteryLevel
import io.github.jonassjoh.kronaby.core.protocol.WatchBattery
import io.github.jonassjoh.kronaby.core.protocol.WatchBatteryAlert
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.LocalDateTime

data class PhoneAlertSettings(
    val leftBehind: Boolean = false,
    val lowBattery: Boolean = false,
    val batteryThreshold: Int = 15,
    val hourlyChime: Boolean = false,
    val chimeFrom: Int = 8,
    val chimeTo: Int = 22,
    // The watch itself vibrates when it loses the phone (its own firmware alert).
    val phoneOutOfRange: Boolean = false,
    // The chime vibrates the hour in Morse code instead of one pulse.
    val chimeMorse: Boolean = false,
    // Where the main hands point after the pulses, like a notification's; 0 leaves a hand out.
    val lowBatteryHourHand: Int = 0,
    val lowBatteryMinuteHand: Int = 0,
    val chimeHourHand: Int = 0,
    val chimeMinuteHand: Int = 0,
    // The vibration slots (1–3 buzzes) of the watch's own alerts.
    val alertSlots: AlertSlots = AlertSlots(),
    // The watch pulses when it reports a low or critical battery of its own.
    val watchBattery: Boolean = false,
    val watchBatteryPulses: Int = 4,
    val watchBatteryHourHand: Int = 0,
    val watchBatteryMinuteHand: Int = 0,
) {
    val lowBatteryHands: HandTarget? get() = handTarget(lowBatteryHourHand, lowBatteryMinuteHand)
    val chimeHands: HandTarget? get() = handTarget(chimeHourHand, chimeMinuteHand)
    val watchBatteryHands: HandTarget? get() = handTarget(watchBatteryHourHand, watchBatteryMinuteHand)

    private fun handTarget(hourHand: Int, minuteHand: Int): HandTarget? =
        HandTarget.of(hourHand.takeIf { it != 0 }, minuteHand.takeIf { it != 0 })
}

/**
 * Phone-side alerts.
 * - Left behind: the watch disconnected unexpectedly and did not come back within a short grace period → the phone
 *   posts an alarm-style notification (the watch itself cannot be reached any more).
 * - Low phone battery: when the phone drops to the threshold while not charging, the watch pulses.
 */
class PhoneAlerts(
    private val context: Context,
    private val scope: CoroutineScope,
    private val connected: () -> Boolean = { false },
    private val phoneDnd: () -> Boolean = { false },
    private val watchQuiet: () -> Boolean = { false },
    private val log: (String) -> Unit = {},
    private val morseWatch: (hour: Int, hands: HandTarget?) -> Job? = { _, _ -> null },
    private val pulseWatch: (label: String, pulses: Int, hands: HandTarget?) -> Job?,
) {
    private val preferences = context.getSharedPreferences("phone-alerts", Context.MODE_PRIVATE)

    // Shared by all watch slots, like the preferences file behind it.
    private val mutableSettings = sharedSettings ?: MutableStateFlow(
        PhoneAlertSettings(
            preferences.getBoolean("left_behind", false),
            preferences.getBoolean("low_battery", false),
            preferences.getInt("battery_threshold", 15).coerceIn(THRESHOLDS),
            preferences.getBoolean("hourly_chime", false),
            preferences.getInt("chime_from", 8).coerceIn(HOURS),
            preferences.getInt("chime_to", 22).coerceIn(HOURS),
            preferences.getBoolean("phone_out_of_range", false),
            preferences.getBoolean("chime_morse", false),
            preferences.getInt("low_battery_hour_hand", 0).coerceIn(HANDS),
            preferences.getInt("low_battery_minute_hand", 0).coerceIn(HANDS),
            preferences.getInt("chime_hour_hand", 0).coerceIn(HANDS),
            preferences.getInt("chime_minute_hand", 0).coerceIn(HANDS),
            AlertSlots(
                getMoving = preferences.getInt("slot_get_moving", 1).coerceIn(AlertSlots.RANGE),
                stepGoal = preferences.getInt("slot_step_goal", 2).coerceIn(AlertSlots.RANGE),
                phoneOutOfRange = preferences.getInt("slot_phone_out_of_range", 2).coerceIn(AlertSlots.RANGE),
                alarm = preferences.getInt("slot_alarm", 3).coerceIn(AlertSlots.RANGE),
            ),
            preferences.getBoolean("watch_battery", false),
            preferences.getInt("watch_battery_pulses", 4).coerceIn(PULSES),
            preferences.getInt("watch_battery_hour_hand", 0).coerceIn(HANDS),
            preferences.getInt("watch_battery_minute_hand", 0).coerceIn(HANDS),
        ),
    ).also { sharedSettings = it }
    val settings = mutableSettings.asStateFlow()
    private var armed = false
    private var lossJob: Job? = null
    private var batteryWarned = false
    private var batteryListening = false

    // A sleeping phone pauses coroutine delays; the grace period after a lost link has to run on time regardless.
    private val graceLock = context.getSystemService(PowerManager::class.java)
        ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "KronabyUnofficial:LeftBehind")
        ?.apply { setReferenceCounted(false) }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            intent ?: return
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            if (level < 0 || scale <= 0) return
            batteryChanged(
                level * 100 / scale,
                status == BatteryManager.BATTERY_STATUS_CHARGING ||
                    status == BatteryManager.BATTERY_STATUS_FULL,
            )
        }
    }

    init {
        // Android reports the battery every few minutes (level, temperature, voltage); listen only while the alert
        // is on. The settings are shared, so this also follows a change made on another watch slot.
        scope.launch {
            settings.map { it.lowBattery }.distinctUntilChanged().collect { enabled ->
                if (enabled && !batteryListening) {
                    ContextCompat.registerReceiver(
                        context,
                        batteryReceiver,
                        IntentFilter(Intent.ACTION_BATTERY_CHANGED),
                        ContextCompat.RECEIVER_NOT_EXPORTED,
                    )
                } else if (!enabled && batteryListening) {
                    runCatching { context.unregisterReceiver(batteryReceiver) }
                }
                batteryListening = enabled
                if (!enabled) batteryWarned = false
            }
        }
        // The scope ends when the watch slot is removed.
        scope.coroutineContext[Job]?.invokeOnCompletion {
            if (batteryListening) runCatching { context.unregisterReceiver(batteryReceiver) }
        }
        // Hourly chime: the watch pulses on every full hour; silent in the watch's quiet hours and in phone DND.
        scope.launch {
            settings.map { it.hourlyChime }.distinctUntilChanged().collectLatest { enabled ->
                // With the "Alarms & reminders" consent an exact alarm wakes the phone on the hour (ChimeAlarm).
                if (enabled) ChimeAlarm.schedule(context) else ChimeAlarm.cancel(context)
                while (enabled) {
                    val now = LocalDateTime.now()
                    val next = now.withMinute(0).withSecond(0).withNano(0).plusHours(1)
                    delay(Duration.between(now, next).toMillis().coerceAtLeast(1_000))
                    // Without the consent this timer is all there is. It stands still while the phone sleeps, and a
                    // chime long after the hour would only mislead.
                    val late = Duration.between(next, LocalDateTime.now()).toMillis()
                    if (late in 0..CHIME_TOLERANCE_MILLIS && !ChimeAlarm.exactAllowed(context)) chime()
                }
            }
        }
    }

    /** The chime now (one pulse, or the hour in Morse code), unless the watch's quiet hours or the phone's Do Not Disturb forbid it. Returns the job under way, null when nothing is sent. */
    fun chime(): Job? {
        if (!settings.value.hourlyChime) return null
        val reason = when {
            !connected() -> "watch not connected"
            phoneDnd() -> "phone is in Do Not Disturb"
            watchQuiet() -> "watch quiet hours"
            else -> null
        }
        return if (reason != null) {
            log("Hourly chime skipped: $reason")
            null
        } else if (settings.value.chimeMorse) {
            val hour = LocalDateTime.now().hour
            log("Hourly chime sent: $hour in Morse code")
            morseWatch(hour, settings.value.chimeHands)
        } else {
            log("Hourly chime sent")
            pulseWatch("Hourly chime", CHIME_PULSES, settings.value.chimeHands)
        }
    }

    /** Arms the exact alarm again, e.g. after the consent was given in Android's settings. */
    fun refreshChime() {
        if (settings.value.hourlyChime) ChimeAlarm.schedule(context)
    }

    fun configure(value: PhoneAlertSettings) {
        preferences.edit()
            .putBoolean("left_behind", value.leftBehind)
            .putBoolean("low_battery", value.lowBattery)
            .putInt("battery_threshold", value.batteryThreshold)
            .putBoolean("hourly_chime", value.hourlyChime)
            .putInt("chime_from", value.chimeFrom)
            .putInt("chime_to", value.chimeTo)
            .putBoolean("phone_out_of_range", value.phoneOutOfRange)
            .putBoolean("chime_morse", value.chimeMorse)
            .putInt("low_battery_hour_hand", value.lowBatteryHourHand)
            .putInt("low_battery_minute_hand", value.lowBatteryMinuteHand)
            .putInt("chime_hour_hand", value.chimeHourHand)
            .putInt("chime_minute_hand", value.chimeMinuteHand)
            .putInt("slot_get_moving", value.alertSlots.getMoving)
            .putInt("slot_step_goal", value.alertSlots.stepGoal)
            .putInt("slot_phone_out_of_range", value.alertSlots.phoneOutOfRange)
            .putInt("slot_alarm", value.alertSlots.alarm)
            .putBoolean("watch_battery", value.watchBattery)
            .putInt("watch_battery_pulses", value.watchBatteryPulses)
            .putInt("watch_battery_hour_hand", value.watchBatteryHourHand)
            .putInt("watch_battery_minute_hand", value.watchBatteryMinuteHand)
            .apply()
        mutableSettings.value = value
    }

    /** The watch is connected and ready. */
    fun ready() {
        armed = true
        lossJob?.cancel()
        context.getSystemService(NotificationManager::class.java).cancel(LEFT_BEHIND_ID)
    }

    fun intentionalDisconnect() {
        armed = false
        lossJob?.cancel()
    }

    fun disconnected() {
        if (!armed) return
        armed = false
        if (!settings.value.leftBehind) return
        lossJob?.cancel()
        lossJob = scope.launch {
            try {
                runCatching { graceLock?.acquire(GRACE_MILLIS + GRACE_LOCK_MARGIN_MILLIS) }
                // Short drop-outs reconnect on their own; only warn when the watch stays away.
                delay(GRACE_MILLIS)
                if (!connected()) notifyLeftBehind()
            } finally {
                runCatching { if (graceLock?.isHeld == true) graceLock.release() }
            }
        }
    }

    /**
     * The ready watch in [slot] reported its own battery. It is warned about once per step down; the level warned
     * about is kept, because a watch with a weak battery reconnects (and reports) again and again.
     */
    fun watchBatteryReported(slot: Int, battery: WatchBattery) {
        val level = WatchBatteryAlert.level(battery) ?: return
        val key = watchBatteryKey(slot)
        val alerted = preferences.getString(key, null)?.let { name ->
            BatteryLevel.entries.firstOrNull { it.name == name }
        }
        if (level == BatteryLevel.NORMAL) {
            if (alerted != null) preferences.edit().remove(key).apply()
            return
        }
        val current = settings.value
        if (!current.watchBattery || !WatchBatteryAlert.due(level, alerted) || !connected()) return
        preferences.edit().putString(key, level.name).apply()
        log("Low watch battery alert sent: ${level.name.lowercase()}")
        pulseWatch("Low watch battery", current.watchBatteryPulses, current.watchBatteryHands)
    }

    /** The watch slot was removed: a later slot with that number starts without a level warned about. */
    fun forgetWatchBattery(slot: Int) = preferences.edit().remove(watchBatteryKey(slot)).apply()

    private fun watchBatteryKey(slot: Int) = "watch_battery_alerted_$slot"

    private fun batteryChanged(percent: Int, charging: Boolean) {
        val current = settings.value
        if (!current.lowBattery) return
        if (charging || percent > current.batteryThreshold + REARM_MARGIN) {
            batteryWarned = false
            return
        }
        // Without a ready watch nothing pulses, so the warning stays due for the next battery report.
        if (!batteryWarned && percent <= current.batteryThreshold && connected()) {
            batteryWarned = true
            pulseWatch("Low phone battery", LOW_BATTERY_PULSES, current.lowBatteryHands)
        }
    }

    private fun notifyLeftBehind() {
        val manager = context.getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL,
            context.getString(R.string.alerts_left_behind_channel),
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            setSound(
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build(),
            )
            enableVibration(true)
        }
        manager.createNotificationChannel(channel)
        if (!manager.areNotificationsEnabled()) return
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
        val content = launch?.let {
            android.app.PendingIntent.getActivity(context, 0, it, android.app.PendingIntent.FLAG_IMMUTABLE)
        }
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle(context.getString(R.string.alerts_left_behind_title))
            .setContentText(context.getString(R.string.alerts_left_behind_text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setContentIntent(content)
            .build()
        manager.notify(LEFT_BEHIND_ID, notification)
    }

    companion object {
        private var sharedSettings: MutableStateFlow<PhoneAlertSettings>? = null
        val THRESHOLDS = 5..50
        val HOURS = 0..23
        val HANDS = 0..12
        val PULSES = 1..5
        private const val CHIME_PULSES = 1
        private const val CHANNEL = "left_behind"
        private const val LEFT_BEHIND_ID = 4201
        private const val GRACE_MILLIS = 120_000L
        private const val GRACE_LOCK_MARGIN_MILLIS = 5_000L
        private const val CHIME_TOLERANCE_MILLIS = 120_000L
        private const val REARM_MARGIN = 5
        private const val LOW_BATTERY_PULSES = 3
    }
}
