package io.github.jonassjoh.kronaby.core.dial

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

enum class DialContent {
    TIME,
    WORLD_TIME,
    TEMPERATURE,
    SUN,
    RAIN,
    STEPS,
    PHONE_BATTERY,
    DATE,
    DAY_OF_WEEK,
    DATE_WEEKDAY,
    UV_INDEX,
    HOME_ASSISTANT,
    DAY_PROGRESS,
    YEAR_PROGRESS,
    MOON_PHASE,
    HUMIDITY,
    WIND,
    AIR_QUALITY,
    NEXT_ALARM,
    NEXT_EVENT,
}
enum class TemperatureUnit { CELSIUS, FAHRENHEIT }

// THIRTY: a 0–30 scale over the full turn, as printed on the Apex 43 mm right subdial (12° per degree).
enum class TemperatureScale { MINUTES, HUNDRED, THIRTY }
enum class RainPeriod { NEXT_HOUR, REST_OF_DAY }

enum class UvPeriod { CURRENT_HOUR, DAILY_MAXIMUM }

/**
 * Dials this app may change. `comp_def` and `remote_data` are positional, so the lock is a prefix of the faces:
 * all, the main dial only, or none. DialWriter enforces it for every dial write.
 */
enum class DialAccess {
    ALL,
    MAIN,
    NONE,
    ;

    fun writableFaces(faceCount: Int): Int {
        val faces = faceCount.coerceIn(0, DialWriter.MAX_FACES)
        return when (this) {
            ALL -> faces
            MAIN -> faces.coerceAtMost(1)
            NONE -> 0
        }
    }

    companion object {
        /** Choices that differ on this watch: a single-face watch has no separate "main dial only". */
        fun options(faceCount: Int): List<DialAccess> = if (faceCount <= 1) listOf(ALL, NONE) else entries.toList()
    }
}

/** Zone identifiers are interpreted by the platform's current timezone database. */
data class DialSettings(
    val content: DialContent = DialContent.TIME,
    val zone: String = "UTC",
    val homeTime: Boolean = false,
    val homeZone: String = "UTC",
    val feelsLike: Boolean = false,
    val unit: TemperatureUnit = TemperatureUnit.CELSIUS,
    val scale: TemperatureScale = TemperatureScale.MINUTES,
    val rainPeriod: RainPeriod = RainPeriod.NEXT_HOUR,
    val uvPeriod: UvPeriod = UvPeriod.CURRENT_HOUR,
    // World time, next alarm and next calendar event on a 24-hour subdial (one turn per day), e.g. the Apex 43 mm
    // left subdial.
    val twentyFourHour: Boolean = false,
    // A Home Assistant sensor, mapped from [haMin, haMax] onto the 0–100 scale (100 at minute 50).
    val haEntity: String = "",
    val haMin: Int = 0,
    val haMax: Int = 100,
)

data class DialConfiguration(
    // An untouched installation never writes default complications on connection.
    val configured: Boolean = false,
    val followPhone: Boolean = true,
    val timeZone: String = "UTC",
    val dials: List<DialSettings> = List(3) { DialSettings() },
    // Restore only and Off leave clock and dials to another app, such as the official one, keeping these settings.
    val mode: WatchFaceMode = WatchFaceMode.RESTORE_ONLY,
    val access: DialAccess = DialAccess.ALL,
    // Restore only: also set the watch clock (phone or chosen zone) when a temporary display ends.
    val restoreSetsTime: Boolean = true,
) {
    init {
        require(dials.size == 3)
    }

    /** Only a saved face in Managed mode is kept up to date on the watch. */
    val managed: Boolean get() = configured && mode == WatchFaceMode.MANAGED

    /** Temporary displays need a face to return to: the managed face, or the return-to face. */
    val temporaryDisplays: Boolean get() = managed || mode == WatchFaceMode.RESTORE_ONLY

    /** In Restore only, dials return to watch-owned content; other saved choices fall back to normal time. */
    fun writtenDials(): List<DialSettings> = if (mode == WatchFaceMode.RESTORE_ONLY) {
        dials.map { if (returnToContent(it.content)) it else DialSettings(zone = it.zone, homeZone = it.homeZone) }
    } else {
        dials
    }
}

data class HandAngles(val hour: Int, val minute: Int) {
    init {
        require(hour in 0..359 && minute in 0..359)
    }
}

/** Small reusable feature contract: data selection and rendering are independent of buttons and BLE. */
interface DialFeature {
    val content: DialContent
    val requirement: DialRequirement get() = DialRequirement.REMOTE_DATA
    val usesWeather: Boolean get() = false
    val usesPhoneBattery: Boolean get() = false
    val usesHomeAssistant: Boolean get() = false
    val nativeMode: Int? get() = null
    fun render(settings: DialSettings, input: DialInput): HandAngles?
}

enum class DialRequirement {
    CLOCK,
    WORLD_TIME,
    REMOTE_DATA,
    STEPS,
    PHONE_BATTERY,
    DATE,
    DAY_OF_WEEK,
    UV_INDEX,

    // A value the phone works out by itself, shown on a printed 0–100 scale (or the main dial's minute marks).
    PERCENT,

    // Two values at once, one per main hand: only the main dial has two hands.
    MAIN_HANDS,
}

data class DialInput(
    val hour: Int = 0,
    val minute: Int = 0,
    val temperatureCelsius: Double? = null,
    val apparentCelsius: Double? = null,
    val rainPercent: Double? = null,
    val sunHour: Int? = null,
    val sunMinute: Int? = null,
    val phoneBatteryPercent: Double? = null,
    val uvIndex: Double? = null,
    val uvScale: UvDialScale? = null,
    val homeAssistant: Map<String, Double> = emptyMap(),
    val dayPercent: Double? = null,
    val yearPercent: Double? = null,
    val moonPercent: Double? = null,
    val humidityPercent: Double? = null,
    val windKmh: Double? = null,
    val airQualityIndex: Double? = null,
    // Minute of the day of the phone's next alarm and of the next calendar event, when within 24 hours.
    val alarmMinuteOfDay: Int? = null,
    val eventMinuteOfDay: Int? = null,
    // Date in the watch clock's zone: day of the month, and the weekday counted from the first day of the week
    // (1–7).
    val dayOfMonth: Int? = null,
    val weekdayNumber: Int? = null,
    // The dial's printed scale only offers 0–24: a fact about the watch, not a saved setting.
    val twentyFourHourOnly: Boolean = false,
)

fun clockHands(hour: Int, minute: Int): HandAngles {
    require(hour in 0..23 && minute in 0..59)
    return HandAngles((hour % 12) * 30 + minute / 2, minute * 6)
}

class TimeDialFeature(override val content: DialContent = DialContent.TIME) : DialFeature {
    override val requirement get() = if (content ==
        DialContent.TIME
    ) {
        DialRequirement.CLOCK
    } else {
        DialRequirement.WORLD_TIME
    }
    init {
        require(content == DialContent.TIME || content == DialContent.WORLD_TIME)
    }
    override fun render(settings: DialSettings, input: DialInput): HandAngles {
        if (content == DialContent.WORLD_TIME && settings.twentyFourHour) {
            val degrees = (input.hour * 60 + input.minute) / 4 % 360
            return HandAngles(degrees, degrees)
        }
        return clockHands(input.hour, input.minute)
    }
}

class TemperatureDialFeature : DialFeature {
    override val content = DialContent.TEMPERATURE
    override val usesWeather = true
    override fun render(settings: DialSettings, input: DialInput): HandAngles? {
        val value = temperatureValue(settings, input) ?: return null
        // Minute scale spans 60; the printed 0–100 scale spans 120 (100 at minute 50); 0–30 spans the full turn.
        val divisor = when (settings.scale) {
            TemperatureScale.MINUTES -> 60
            TemperatureScale.HUNDRED -> 120
            TemperatureScale.THIRTY -> 30
        }
        val degrees = ((value.roundToInt() * 360 / divisor) % 360 + 360) % 360
        return HandAngles(degrees, degrees)
    }
}

class SunDialFeature : DialFeature {
    override val content = DialContent.SUN
    override val usesWeather = true
    override fun render(settings: DialSettings, input: DialInput): HandAngles? {
        val hour = input.sunHour ?: return null
        val minute = input.sunMinute ?: return null
        // Only the dial's scale decides: this content has no 24-hour switch, and a saved flag can be left from
        // another content.
        if (!input.twentyFourHourOnly) return clockHands(hour, minute)
        val degrees = (hour * 60 + minute) / 4 % 360
        return HandAngles(degrees, degrees)
    }
}

class RainDialFeature : DialFeature {
    override val content = DialContent.RAIN
    override val usesWeather = true
    override fun render(settings: DialSettings, input: DialInput): HandAngles? {
        val percent = input.rainPercent ?: return null
        if (!percent.isFinite() || percent !in 0.0..100.0) return null
        // 2% per minute mark: 100% points to minute 50 (300 degrees).
        val degrees = (percent * 3).roundToInt()
        return HandAngles(degrees, degrees)
    }
}

/** Firmware-owned progress; never renders a cached phone count as live watch data. */
class StepsDialFeature : DialFeature {
    override val content = DialContent.STEPS
    override val requirement = DialRequirement.STEPS

    // Steps complication mode, also present in firmware 20180515's mode table.
    override val nativeMode = 4
    override fun render(settings: DialSettings, input: DialInput): HandAngles? = null
}

/** The watch owns date advancement, using the synchronized base clock. */
class DateDialFeature : DialFeature {
    override val content = DialContent.DATE
    override val requirement = DialRequirement.DATE
    override val nativeMode = 0
    override fun render(settings: DialSettings, input: DialInput): HandAngles? = null
}

/**
 * Date and weekday together on the main dial, drawn by the phone: the minute hand on the day's minute mark like
 * the watch's own date, the hour hand on the weekday's hour number.
 */
class DateWeekdayDialFeature : DialFeature {
    override val content = DialContent.DATE_WEEKDAY
    override val requirement = DialRequirement.MAIN_HANDS
    override fun render(settings: DialSettings, input: DialInput): HandAngles? {
        val day = input.dayOfMonth?.takeIf { it in 1..31 } ?: return null
        val weekday = input.weekdayNumber?.takeIf { it in 1..7 } ?: return null
        return HandAngles(weekday * 30, day * 6)
    }
}

/** Content for two hands fits the main dial only, whatever the watch: known before a watch is connected. */
fun dialSlotPossible(content: DialContent, index: Int): Boolean =
    dialFeature(content).requirement != DialRequirement.MAIN_HANDS || index == 0

/** A weekday's number when the week starts on [firstIsoDay]; both are ISO days, Monday = 1 … Sunday = 7. */
fun weekdayNumber(isoDay: Int, firstIsoDay: Int): Int {
    require(isoDay in 1..7 && firstIsoDay in 1..7)
    return (isoDay - firstIsoDay + 7) % 7 + 1
}

class DayOfWeekDialFeature : DialFeature {
    override val content = DialContent.DAY_OF_WEEK
    override val requirement = DialRequirement.DAY_OF_WEEK

    // Weekday complication mode.
    override val nativeMode = 28
    override fun render(settings: DialSettings, input: DialInput): HandAngles? = null
}

class UvIndexDialFeature : DialFeature {
    override val content = DialContent.UV_INDEX
    override val requirement = DialRequirement.UV_INDEX
    override val usesWeather = true
    override fun render(settings: DialSettings, input: DialInput): HandAngles? {
        val value = input.uvIndex ?: return null
        val scale = input.uvScale ?: return null
        if (!value.isFinite() || value < 0) return null
        val angle = (value.coerceAtMost(scale.maximum) / scale.divisor * 360).toInt()
        return HandAngles(angle, angle)
    }
}

class PhoneBatteryDialFeature : DialFeature {
    override val content = DialContent.PHONE_BATTERY
    override val requirement = DialRequirement.PHONE_BATTERY
    override val usesPhoneBattery = true
    override fun render(settings: DialSettings, input: DialInput): HandAngles? {
        val percent = input.phoneBatteryPercent ?: return null
        if (!percent.isFinite() || percent !in 0.0..100.0) return null
        // ceil(fraction * 300); both hands use the same angle.
        val angle = ceil(percent * 3).toInt()
        return HandAngles(angle, angle)
    }
}

/**
 * A percentage on the printed 0–100 scale: 2% per minute mark, 100% at minute 50 (300 degrees). Used for the
 * part of the day and of the year that has passed, and for the moon's cycle (0 new, 50 full, back to new at 100).
 */
class PercentDialFeature(
    override val content: DialContent,
    override val usesWeather: Boolean = false,
    // Open-ended values (wind speed, air quality index) stop at the end of the scale instead of wrapping around.
    private val capped: Boolean = false,
    private val value: (DialInput) -> Double?,
) : DialFeature {
    override val requirement = DialRequirement.PERCENT
    override fun render(settings: DialSettings, input: DialInput): HandAngles? {
        val percent = value(input)?.let { if (capped) it.coerceAtMost(100.0) else it } ?: return null
        if (!percent.isFinite() || percent !in 0.0..100.0) return null
        val angle = (percent * 3).toInt()
        return HandAngles(angle, angle)
    }
}

/** A time of day as clock hands, or as one turn per day on a 24-hour dial. Unknown stays unknown. */
class TimeOfDayDialFeature(override val content: DialContent, private val minuteOfDay: (DialInput) -> Int?) :
    DialFeature {
    override fun render(settings: DialSettings, input: DialInput): HandAngles? {
        val minute = minuteOfDay(input)?.takeIf { it in 0 until MINUTES_PER_DAY } ?: return null
        if (!settings.twentyFourHour) return clockHands(minute / 60, minute % 60)
        val degrees = minute / 4 % 360
        return HandAngles(degrees, degrees)
    }
}

fun dayProgressPercent(minuteOfDay: Int): Double = minuteOfDay.coerceIn(0, MINUTES_PER_DAY) * 100.0 / MINUTES_PER_DAY

fun yearProgressPercent(dayOfYear: Int, daysInYear: Int, minuteOfDay: Int): Double =
    ((dayOfYear - 1) + minuteOfDay.toDouble() / MINUTES_PER_DAY).coerceIn(0.0, daysInYear.toDouble()) * 100 /
        daysInYear

/**
 * Where the moon is in its cycle: 0 new moon, 25 first quarter, 50 full moon, 75 last quarter. Counted in mean
 * synodic months from the new moon of 2000-01-06 18:14 UTC; the real moon is up to about half a day off that mean.
 */
fun moonCyclePercent(epochSeconds: Long): Double {
    val cycles = (epochSeconds - REFERENCE_NEW_MOON_EPOCH_SECONDS) / SYNODIC_MONTH_SECONDS
    return (cycles - floor(cycles)) * 100
}

/** The eighth of the cycle, 0 = new moon … 4 = full moon … 7 = waning crescent, each centred on its event. */
fun moonPhaseIndex(cyclePercent: Double): Int = ((cyclePercent / 12.5 + 0.5).toInt() % 8 + 8) % 8

private const val MINUTES_PER_DAY = 1440
private const val REFERENCE_NEW_MOON_EPOCH_SECONDS = 947_182_440L
private const val SYNODIC_MONTH_SECONDS = 29.530588853 * 86_400

fun phoneBatteryPercentage(level: Int, scale: Int): Double? =
    if (scale > 0 && level in 0..scale) level.toDouble() * 100 / scale else null

val dialFeatures: List<DialFeature> = listOf(
    TimeDialFeature(),
    TimeDialFeature(DialContent.WORLD_TIME),
    TemperatureDialFeature(),
    SunDialFeature(),
    RainDialFeature(),
    StepsDialFeature(),
    DateDialFeature(),
    DayOfWeekDialFeature(),
    DateWeekdayDialFeature(),
    UvIndexDialFeature(),
    PhoneBatteryDialFeature(),
    HomeAssistantDialFeature(),
    PercentDialFeature(DialContent.DAY_PROGRESS) { it.dayPercent },
    PercentDialFeature(DialContent.YEAR_PROGRESS) { it.yearPercent },
    PercentDialFeature(DialContent.MOON_PHASE) { it.moonPercent },
    PercentDialFeature(DialContent.HUMIDITY, usesWeather = true) { it.humidityPercent },
    PercentDialFeature(DialContent.WIND, usesWeather = true, capped = true) { it.windKmh },
    PercentDialFeature(DialContent.AIR_QUALITY, usesWeather = true, capped = true) { it.airQualityIndex },
    TimeOfDayDialFeature(DialContent.NEXT_ALARM) { it.alarmMinuteOfDay },
    TimeOfDayDialFeature(DialContent.NEXT_EVENT) { it.eventMinuteOfDay },
)

fun dialFeature(content: DialContent): DialFeature = dialFeatures.single { it.content == content }

fun temperatureValue(settings: DialSettings, input: DialInput): Double? {
    val celsius = (if (settings.feelsLike) input.apparentCelsius else input.temperatureCelsius) ?: return null
    if (!celsius.isFinite() || celsius !in -150.0..150.0) return null
    return if (settings.unit == TemperatureUnit.FAHRENHEIT) celsius * 9 / 5 + 32 else celsius
}

/** A target five hours behind is represented by [19, 0], never a negative offset. */
fun forwardTimeDifference(baseMinutes: Int, targetMinutes: Int): Pair<Int, Int> {
    val difference = ((targetMinutes - baseMinutes) % 1440 + 1440) % 1440
    return difference / 60 to difference % 60
}

/** A numeric Home Assistant state on a dial, min → 0°, max → 300° (the printed 0–100 end), clamped. */
class HomeAssistantDialFeature : DialFeature {
    override val content = DialContent.HOME_ASSISTANT
    override val usesHomeAssistant = true
    override fun render(settings: DialSettings, input: DialInput): HandAngles? {
        if (settings.haEntity.isBlank() || settings.haMax <= settings.haMin) return null
        val value = input.homeAssistant[settings.haEntity]?.takeIf { it.isFinite() } ?: return null
        val fraction = ((value - settings.haMin) / (settings.haMax - settings.haMin)).coerceIn(0.0, 1.0)
        val degrees = (fraction * HA_SPAN).roundToInt() % 360
        return HandAngles(degrees, degrees)
    }

    private companion object {
        const val HA_SPAN = 300
    }
}
