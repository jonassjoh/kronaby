package io.github.jonassjoh.kronaby.core.protocol

import io.github.jonassjoh.kronaby.core.dial.HandAngles
import io.github.jonassjoh.kronaby.core.schedules.MovingReminder
import io.github.jonassjoh.kronaby.core.schedules.WeeklyAlarm
import io.github.jonassjoh.kronaby.core.schedules.validAlarmSchedule

object WatchProtocol {
    // Diagnostic discovery bound; not a claim about the firmware's maximum map size.
    const val COMMAND_MAP_PAGE_LIMIT = 16
    const val SERVICE = "6e406d41-b5a3-f393-e0a9-e6414d494e41"
    const val COMMAND = "6e401980-b5a3-f393-e0a9-e6414d494e41"
    const val EVENTS = "6e401981-b5a3-f393-e0a9-e6414d494e41"

    // vibrator_start takes an odd-length on/off duration list of at most 17 entries (docs/protocol.md),
    // so one pattern holds at most 9 pulses with a pause between each.
    private const val MAX_VIBRATION_PATTERN_ENTRIES = 17
    const val MAX_VIBRATION_PULSES = (MAX_VIBRATION_PATTERN_ENTRIES + 1) / 2
    private const val COMMAND_MAP_BOOTSTRAP_ID: Byte = 0
    private const val SHORT_VIBRATION_DURATION_MILLIS = 150
    private const val FEEDBACK_PAUSE_MILLIS = 100
    private const val STOP_VIBRATION_ARGUMENT = 0

    // Verified mode table in firmware 20180515.01: main remote1=3, normal time=5.
    private const val MAIN_REMOTE_MODE = 3
    private const val NORMAL_TIME_MODE = 5

    fun mainRemoteDisplay(commandId: Int): ByteArray = packet(commandId, listOf(MAIN_REMOTE_MODE))

    fun normalTimeDisplay(commandId: Int): ByteArray = packet(commandId, listOf(NORMAL_TIME_MODE))

    fun defaultDials(commandId: Int, modes: List<Int>): ByteArray {
        require(modes.size in 1..3 && modes.all { it in setOf(0, 1, 3, 4, 5, 10, 28, 36) })
        return packet(commandId, modes)
    }

    // Alarm records are flattened into one list; disabled entries stay phone-side.
    fun alarms(commandId: Int, alarms: List<WeeklyAlarm>): ByteArray {
        require(validAlarmSchedule(alarms))
        return packet(
            commandId,
            alarms.filter { it.enabled }.flatMap {
                listOf(it.minuteOfDay / 60, it.minuteOfDay % 60, it.weekdayMask)
            },
        )
    }

    // Stillness (Get moving) takes four ordered integers; zeros disable it.
    fun stillness(commandId: Int, reminder: MovingReminder): ByteArray = packet(commandId, reminder.payload())

    fun remoteDials(commandId: Int, hands: List<HandAngles>): ByteArray {
        require(hands.size in 1..3)
        return packet(commandId, hands.flatMap { listOf(it.hour, it.minute) })
    }

    /**
     * One triple per remote slot (main, small dial 1, small dial 2): minutes a value stays shown after it was
     * written, then the hour and minute hand positions shown instead. The official app (12.15.2) sends
     * `[120, 0, 0]` for temperature.
     * A watch that never got it reports zeros; the Apex then drops a value to 0 seconds after showing it.
     */
    fun remoteDataConfig(commandId: Int, slots: Int): ByteArray {
        require(slots in 1..3)
        return packet(commandId, List(slots) { listOf(REMOTE_DATA_MINUTES, 0, 0) }.flatten())
    }

    fun timezone(commandId: Int, hours: Int, minutes: Int): ByteArray {
        require(hours in 0..23 && minutes in 0..59)
        return packet(commandId, listOf(hours, minutes))
    }

    fun clockTime(commandId: Int, fields: List<Int>, utcOffset: Boolean): ByteArray {
        require(fields.size == if (utcOffset) 8 else 7)
        require(fields[0] in 1..9999 && fields[1] in 1..12 && fields[2] in 1..31)
        require(fields[3] in 0..23 && fields[4] in 0..59 && fields[5] in 0..59 && fields[6] in 0..6)
        val leap = fields[0] % 4 == 0 && (fields[0] % 100 != 0 || fields[0] % 400 == 0)
        val days = when (fields[1]) {
            2 -> if (leap) 29 else 28
            4, 6, 9, 11 -> 30
            else -> 31
        }
        require(fields[2] <= days)
        if (utcOffset) require(fields[7] in -1080..1080)
        return packet(commandId, fields)
    }

    fun remoteHandAngles(commandId: Int, hours: Int, minutes: Int): ByteArray {
        require(hours in 0..359 && minutes in 0..359)
        return packet(commandId, listOf(hours, minutes))
    }

    // Bootstrap GET format observed on the Sekel: [command ID, page as int32].
    fun mapRequest(page: Int): ByteArray {
        require(page in 0 until COMMAND_MAP_PAGE_LIMIT) { "Invalid command-map page" }
        return MessagePack.encodeInt32Pair(COMMAND_MAP_BOOTSTRAP_ID, page)
    }

    fun commandPage(bytes: ByteArray): Map<Int, String> {
        val envelope = MessagePack.decode(bytes) as? Map<*, *> ?: error("Expected command-map envelope")
        require(envelope.containsKey(0L)) { "Missing command-map response key" }
        val payload = envelope[0L] ?: return emptyMap()
        require(payload is Map<*, *>) { "Expected command-map entries" }

        return payload.entries.associate { (key, value) ->
            require(key is Long && key in 0..65535) { "Invalid command ID" }
            require(value is String && value.isNotBlank()) { "Invalid command name" }
            key.toInt() to value
        }
    }

    /**
     * "Stronger vibrations". The motor has no power control, so stronger means longer pulses; 400 ms on and
     * 300 ms off follow the official app's Stronger patterns (victorcrimea/kronaby, vibrator_config).
     */
    var strongerVibrations: Boolean = false
    private const val STRONG_VIBRATION_DURATION_MILLIS = 400
    private const val STRONG_PAUSE_MILLIS = 300
    private val pulseMillis
        get() = if (strongerVibrations) STRONG_VIBRATION_DURATION_MILLIS else SHORT_VIBRATION_DURATION_MILLIS
    private val pauseMillis get() = if (strongerVibrations) STRONG_PAUSE_MILLIS else FEEDBACK_PAUSE_MILLIS

    fun vibration(commandId: Int): ByteArray = packet(commandId, listOf(pulseMillis))

    fun feedbackVibrations(commandId: Int, count: Int): ByteArray {
        require(count in 1..MAX_VIBRATION_PULSES)
        val pattern = List(count * 2 - 1) { index -> if (index % 2 == 0) pulseMillis else pauseMillis }
        return packet(commandId, pattern)
    }

    /**
     * Which of the watch's three vibration slots its own alerts use (victorcrimea/kronaby, alert_assign). A
     * type without a slot stays silent, and nothing sets them on a watch that never met the official app. By
     * default slot 1 (one buzz): get moving. Slot 2 (two): step goal, and the phone out of range when
     * [phoneOutOfRange]. Slot 3 (three): alarm. [slots] moves them.
     */
    fun alertAssign(
        commandId: Int,
        phoneOutOfRange: Boolean,
        alarm: Boolean = true,
        slots: AlertSlots = AlertSlots(),
    ): ByteArray = packet(
        commandId,
        AlertSlots.RANGE.map { slot ->
            (if (slots.getMoving == slot) ALERT_STILLNESS else 0) or
                (if (slots.stepGoal == slot) ALERT_STEP_GOAL else 0) or
                (if (phoneOutOfRange && slots.phoneOutOfRange == slot) ALERT_DISCONNECT else 0) or
                // Without a slot a ringing alarm goes on silently; that is how its vibration is ended from the phone.
                (if (alarm && slots.alarm == slot) ALERT_ALARM else 0)
        },
    )

    private const val ALERT_ALARM = 0x01
    private const val ALERT_STILLNESS = 0x02
    private const val ALERT_STEP_GOAL = 0x04
    private const val ALERT_DISCONNECT = 0x10

    /** A user-defined on/off pattern in milliseconds (odd length, first entry on). */
    fun customVibration(commandId: Int, pattern: List<Int>): ByteArray {
        require(VibrationPattern.valid(pattern))
        return packet(commandId, pattern)
    }

    /**
     * More pulses than one pattern holds are sent as two patterns of nearly equal length, the longer first
     * (11 = 6 + 5). The pause between them is [feedbackGroupPauseMillis].
     */
    fun pulseGroups(count: Int): List<Int> {
        require(count in 1..MAX_VIBRATION_PULSES * 2)
        return if (count <= MAX_VIBRATION_PULSES) listOf(count) else listOf(count - count / 2, count / 2)
    }

    val feedbackGroupPauseMillis: Long get() = pauseMillis.toLong()

    fun feedbackDurationMillis(count: Int): Long {
        require(count in 1..MAX_VIBRATION_PULSES)
        return (count * pulseMillis + (count - 1) * pauseMillis).toLong()
    }

    /**
     * Ends the watch's setup mode, in which all hands keep spinning after pairing. `{onboarding_done: 1}` as in
     * joakar/kronaby (writeOnboardingDone(true)).
     */
    fun onboardingDone(commandId: Int): ByteArray = packet(commandId, 1)

    /**
     * Side-pusher modes (experimental): `{triggers: [top, bottom]}` with 0 = button events to the app,
     * 1 = camera shutter, 2 = HID media keys (upstream roadmap / victorcrimea). Both pushers are always set together
     * and the value cannot be read back.
     */
    fun triggers(commandId: Int, top: Int, bottom: Int): ByteArray {
        require(top in 0..2 && bottom in 0..2)
        return packet(commandId, listOf(top, bottom))
    }

    /**
     * The watch's own alert slots One/Two/Three (IDs 8–10), as the official app writes them for BT001–BT003 (Apex):
     * Normal pulses the motor in short bursts, Stronger runs it continuously per pulse.
     */
    fun vibratorConfigs(commandId: Int, stronger: Boolean): List<ByteArray> =
        (if (stronger) STRONGER_SLOTS else NORMAL_SLOTS).map { packet(commandId, it) }

    private val NORMAL_SLOTS = listOf(
        listOf(8, 50, 25, 80, 25, 35, 25, 35, 25, 40, 25, 90),
        listOf(9, 31, 30, 61, 30, 110, 300, 31, 30, 61, 30, 110),
        listOf(10, 31, 30, 190, 300, 50, 30, 90, 300, 50, 30, 90),
    )
    private val STRONGER_SLOTS = listOf(
        listOf(8, 600),
        listOf(9, 400, 300, 400),
        listOf(10, 330, 250, 330, 250, 330),
    )

    // Information read request: [command ID, []].
    fun informationRequest(commandId: Int): ByteArray {
        require(commandId in 0..65535) { "Invalid command ID" }
        return MessagePack.encode(listOf(commandId, emptyList<Int>()))
    }

    fun informationResponse(commandId: Int, bytes: ByteArray, lenient: Boolean = false): Map<Long, Any?> {
        val decoded = if (lenient) MessagePack.decodeLenient(bytes).first else MessagePack.decode(bytes)
        val envelope = decoded as? Map<*, *> ?: error("Expected information envelope")
        require(envelope.size == 1 && envelope.containsKey(commandId.toLong())) {
            "Unexpected information response key"
        }
        val payload = envelope[commandId.toLong()] as? Map<*, *> ?: error("Expected information fields")
        return payload.entries.associate { (key, value) ->
            require(key is Long && key in 0..65535) { "Invalid information field ID" }
            key to value
        }
    }

    // vibrator_end takes integer zero, not nil.
    fun stopVibration(commandId: Int): ByteArray = packet(commandId, STOP_VIBRATION_ARGUMENT)

    private fun packet(commandId: Int, payload: Any): ByteArray {
        require(commandId in 0..65535) { "Invalid command ID" }
        return MessagePack.encode(mapOf(commandId to payload))
    }
}

/** How long the watch keeps showing a remote value without a refresh; the official app's value for weather. */
const val REMOTE_DATA_MINUTES = 120

fun ByteArray.toHex(): String = joinToString(" ") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

/** Custom vibration patterns, "on,off,on,…" in milliseconds, plus a few presets. */
object VibrationPattern {
    private const val MAX_ENTRIES = 17
    val DURATION = 20..3000

    val PRESETS: Map<String, List<Int>> = linkedMapOf(
        "long" to listOf(800),
        "short_long" to listOf(150, 150, 600),
        "heartbeat" to listOf(120, 100, 120, 500, 120, 100, 120),
        "sos" to listOf(150, 100, 150, 100, 150, 300, 500, 150, 500, 150, 500, 300, 150, 100, 150, 100, 150),
        "rising" to listOf(100, 150, 250, 150, 500),
    )

    fun valid(pattern: List<Int>): Boolean =
        pattern.size in 1..MAX_ENTRIES && pattern.size % 2 == 1 && pattern.all { it in DURATION }

    fun parse(text: String): List<Int>? {
        PRESETS[text.trim()]?.let { return it }
        val values = text.split(',', ' ', ';').filter { it.isNotBlank() }.map { it.trim().toIntOrNull() ?: return null }
        return values.takeIf(::valid)
    }

    fun durationMillis(pattern: List<Int>): Long = pattern.sum().toLong()
}
