package io.github.jonassjoh.kronaby.android.dial

import io.github.jonassjoh.kronaby.core.dial.DialContent
import io.github.jonassjoh.kronaby.core.dial.DialRequirement
import io.github.jonassjoh.kronaby.core.dial.DialSettings
import io.github.jonassjoh.kronaby.core.dial.DialWriter
import io.github.jonassjoh.kronaby.core.dial.HandAngles
import io.github.jonassjoh.kronaby.core.dial.clockHands
import io.github.jonassjoh.kronaby.core.dial.dialFeature
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * What the watch shows as far as this app knows, for the home-screen watch preview. Kept per watch, so the
 * preview is complete as soon as the app opens instead of only after the first write of the next connection.
 *
 * [modes] are `comp_def` modes, except that a face driven by the clock (world time through remote hands) carries
 * the native mode: the preview works such faces out itself, so they never go stale. [hands] holds remote data or
 * fixed hands as last written. [dials] is the content behind the faces while a temporary display differs from the
 * saved face; it is never stored.
 */
data class ShownFace(
    val faces: Int = 0,
    val twentyFourHourDials: Set<Int> = emptySet(),
    val modes: List<Int> = emptyList(),
    val hands: List<HandAngles?> = emptyList(),
    val dials: List<DialSettings> = emptyList(),
) {
    /** The watch's layout without anything written to its faces. */
    fun cleared(): ShownFace = copy(modes = emptyList(), hands = emptyList(), dials = emptyList())

    /** Same watch layout and the same modes; only remote values may differ. */
    fun sameLayout(other: ShownFace): Boolean =
        faces == other.faces && twentyFourHourDials == other.twentyFourHourDials && modes == other.modes
}

/** "faces;24-hour dials;mode[:hour:minute]|…", e.g. "3;2;5|10:123:123|28". Anything invalid reads as nothing. */
internal object ShownFaceCodec {
    fun encode(value: ShownFace): String = listOf(
        value.faces.toString(),
        value.twentyFourHourDials.sorted().joinToString(","),
        value.modes.indices.joinToString("|") { index ->
            val hands = value.hands.getOrNull(index)
            if (hands == null) "${value.modes[index]}" else "${value.modes[index]}:${hands.hour}:${hands.minute}"
        },
    ).joinToString(";")

    fun decode(text: String): ShownFace? = runCatching {
        val parts = text.split(';')
        require(parts.size == 3)

        val faces = parts[0].toInt()
        require(faces in 0..DialWriter.MAX_FACES)
        val twentyFourHour = parts[1].split(',').filter { it.isNotEmpty() }.map { it.toInt() }.toSet()
        require(twentyFourHour.all { it in 0 until DialWriter.MAX_FACES })
        val entries = parts[2].split('|').filter { it.isNotEmpty() }.map { it.split(':') }
        require(entries.size <= DialWriter.MAX_FACES && entries.all { it.size == 1 || it.size == 3 })

        ShownFace(
            faces,
            twentyFourHour,
            entries.map { it[0].toInt() },
            entries.map { if (it.size == 3) HandAngles(it[1].toInt(), it[2].toInt()) else null },
        )
    }.getOrNull()
}

// `comp_def` modes the watch runs from its own clock (docs/features/watch-face.md).
private const val DATE_MODE = 0
private const val TIME_MODE = 5
private const val WEEKDAY_MODE = 28
private const val FULL_TURN = 360
private const val DATE_MARKS = 31
private const val WEEKDAYS = 7
private const val MINUTES_PER_DEGREE_24H = 4

/**
 * Hands for one face of the home-screen watch preview at [now]: remote data and fixed hands as last written, clock
 * content worked out here. Null when this app cannot know what a subdial shows (nothing saved or written for it, or
 * step progress, which only the watch counts). The main dial tells the time whenever nothing else is known.
 */
internal fun DialState.previewHands(
    index: Int,
    now: Instant,
    phoneZone: ZoneId = ZoneId.systemDefault(),
): HandAngles? {
    shown.hands.getOrNull(index)?.let { return it }

    val managedZone = configuration.managed && !configuration.followPhone
    val base = now.atZone(if (managedZone) ZoneId.of(configuration.timeZone) else phoneZone)
    val fallback = if (index == 0) clockHands(base.hour, base.minute) else null
    val settings = shown.dials.getOrNull(index) ?: configuration.writtenDials().getOrNull(index) ?: return fallback
    // Before anything is written, only a saved face says what the watch shows; an untouched one is another app's.
    val mode = shown.modes.getOrNull(index) ?: clockMode(settings.content).takeIf { configuration.configured }
    val twentyFourHourOnly = index in shown.twentyFourHourDials

    return when (mode) {
        TIME_MODE -> clock(base, twentyFourHourOnly)

        DialWriter.NATIVE_WORLD_TIME_MODE ->
            clock(now.atZone(DialClock.worldZone(settings, phoneZone)), settings.twentyFourHour || twentyFourHourOnly)

        // SUN at the top, then MON … SAT clockwise.
        WEEKDAY_MODE -> if (index == 0) fallback else single(base.dayOfWeek.value % WEEKDAYS * FULL_TURN / WEEKDAYS)

        DATE_MODE -> if (index == 0) fallback else single((base.dayOfMonth - 1) * FULL_TURN / DATE_MARKS)

        else -> fallback
    }
}

/** The mode a saved content runs in when the watch's own clock drives it; null for remote data and step progress. */
private fun clockMode(content: DialContent): Int? {
    val feature = dialFeature(content)
    return when (feature.requirement) {
        DialRequirement.CLOCK -> TIME_MODE
        DialRequirement.WORLD_TIME -> DialWriter.NATIVE_WORLD_TIME_MODE
        DialRequirement.DATE, DialRequirement.DAY_OF_WEEK -> feature.nativeMode
        else -> null
    }
}

private fun clock(time: ZonedDateTime, twentyFourHour: Boolean): HandAngles = if (twentyFourHour) {
    single((time.hour * 60 + time.minute) / MINUTES_PER_DEGREE_24H)
} else {
    clockHands(time.hour, time.minute)
}

private fun single(degrees: Int): HandAngles = HandAngles(degrees, degrees)
