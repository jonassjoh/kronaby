package io.github.jonassjoh.kronaby.android.persistence

import io.github.jonassjoh.kronaby.android.dial.DialSettingsCodec
import io.github.jonassjoh.kronaby.core.profiles.ActiveProfiles
import io.github.jonassjoh.kronaby.core.profiles.ButtonProfile
import io.github.jonassjoh.kronaby.core.profiles.ProfileNotifications
import io.github.jonassjoh.kronaby.core.profiles.ProfilePlace
import io.github.jonassjoh.kronaby.core.profiles.WatchProfile
import io.github.jonassjoh.kronaby.core.protocol.WatchButton
import io.github.jonassjoh.kronaby.core.schedules.AlarmScheduleCodec

/**
 * Pusher profiles, one per line: name, assignments (";"-joined) — tab-separated. Older lines have eight to ten
 * fields: name, days, start, end, lat, lon, radius, assignments, notifications, button (a pusher the profile was
 * limited to); their rules now belong to watch profiles ([decodeLegacyWatchProfiles]).
 *
 * Watch profiles, one per line: name, days, start, end, lat, lon, radius, notifications, the pusher profile for the
 * top, crown and bottom pusher (empty = keep the current one), then the watch face (the three dials, empty = none
 * saved) and the alarms (empty = none saved) — tab-separated. Older lines end after the pushers.
 */
internal object ProfileCodec {
    fun encode(profiles: List<ButtonProfile>): String = profiles.joinToString("\n") { p ->
        clean(p.name) + "\t" + AssignmentCodec.encode(p.assignments).sorted().joinToString(";")
    }

    fun decode(text: String): List<ButtonProfile> = fields(text).mapNotNull { f ->
        runCatching {
            when (f.size) {
                2 -> ButtonProfile(f[0], assignments(f[1]))

                in LEGACY_FIELDS -> {
                    // An older one-pusher profile kept only gestures of its own pusher.
                    val button = legacyButton(f)
                    ButtonProfile(f[0], assignments(f[7]).filter { button == null || it.trigger.button == button })
                }

                else -> null
            }
        }.getOrNull()
    }.distinctBy { it.name }

    /**
     * The time, place and notification rules older profiles for all buttons held, as watch profiles of the same
     * name that put that pusher profile on every pusher. Profiles without such rules give none; older one-button
     * profiles never switched by themselves and give none either.
     */
    fun decodeLegacyWatchProfiles(text: String): List<WatchProfile> = fields(text).mapNotNull { f ->
        runCatching {
            require(f.size in LEGACY_FIELDS && legacyButton(f) == null)
            WatchProfile(
                f[0],
                WatchButton.entries.associateWith { f[0] },
                notifications(f.getOrNull(8)),
                f[1].toInt(),
                f[2].toInt(),
                f[3].toInt(),
                place(f[4], f[5], f[6]),
            ).takeIf { it.automatic || it.notifications != ProfileNotifications.ALL }
        }.getOrNull()
    }.distinctBy { it.name }

    /** Older one-button profiles: name to its button. */
    fun legacyButtons(text: String): Map<String, WatchButton> = fields(text).mapNotNull { f ->
        runCatching { legacyButton(f)?.takeIf { f.size in LEGACY_FIELDS }?.let { f[0] to it } }.getOrNull()
    }.toMap()

    fun encodeWatch(profiles: List<WatchProfile>): String = profiles.joinToString("\n") { p ->
        (
            listOf(
                clean(p.name),
                p.days.toString(),
                p.startMinute.toString(),
                p.endMinute.toString(),
                p.place?.latitude?.toString().orEmpty(),
                p.place?.longitude?.toString().orEmpty(),
                p.place?.radiusMeters?.toString().orEmpty(),
                p.notifications.name,
            ) + WatchButton.entries.map { button -> p.pushers[button]?.let(::clean).orEmpty() } +
                p.face?.joinToString(DIALS) { DialSettingsCodec.encode(it) }.orEmpty() +
                p.alarms?.let(AlarmScheduleCodec::encode).orEmpty()
            ).joinToString("\t")
    }

    fun decodeWatch(text: String): List<WatchProfile> = fields(text).mapNotNull { f ->
        runCatching {
            val pushers = WATCH_FIELDS + WatchButton.entries.size
            require(f.size == pushers || f.size == pushers + 2)
            WatchProfile(
                f[0],
                WatchButton.entries.mapIndexedNotNull { index, button ->
                    f[WATCH_FIELDS + index].takeIf { it.isNotBlank() }?.let { button to it }
                }.toMap(),
                notifications(f[7]),
                f[1].toInt(),
                f[2].toInt(),
                f[3].toInt(),
                place(f[4], f[5], f[6]),
                face(f.getOrNull(pushers)),
                alarms(f.getOrNull(pushers + 1)),
            )
        }.getOrNull()
    }.distinctBy { it.name }

    /** The profile each button uses: one line per button, "button, name", tab-separated. */
    fun encodeActiveButtons(active: ActiveProfiles): String = active.buttons.entries.sortedBy { it.key.wireId }
        .joinToString("\n") { "${it.key.name}\t${clean(it.value)}" }

    fun decodeActiveButtons(text: String): Map<WatchButton, String> = text.lines().mapNotNull { line ->
        runCatching {
            val (button, name) = line.split('\t')
            WatchButton.valueOf(button) to name.also { require(it.isNotBlank()) }
        }.getOrNull()
    }.toMap()

    /**
     * Whether [name] can be a profile's name: without control characters. A tab ends a field here and a line break of
     * any kind ends the profile, so the name read back would not be the one in use.
     */
    fun validName(name: String): Boolean = name.none { it.isISOControl() }

    // Names are checked when they are given; one that holds a control character all the same must not split a line.
    private fun clean(name: String) =
        name.map { character -> if (character.isISOControl()) ' ' else character }.joinToString("")

    // Between the three dials; their own fields are "|"-separated.
    private const val DIALS = "\u001E"
    private const val DIAL_COUNT = 3

    private fun fields(text: String) = text.lines().map { it.split('\t') }.filter { it[0].isNotBlank() }

    private fun assignments(field: String) = AssignmentCodec.decode(field.split(';').filter { it.isNotBlank() }.toSet())

    private fun legacyButton(f: List<String>) = f.getOrNull(9)?.takeIf { it.isNotEmpty() }?.let(WatchButton::valueOf)

    private fun place(latitude: String, longitude: String, radius: String): ProfilePlace? =
        if (latitude.isNotBlank() && longitude.isNotBlank()) {
            ProfilePlace(latitude.toDouble(), longitude.toDouble(), radius.toIntOrNull() ?: ProfilePlace.DEFAULT_RADIUS)
        } else {
            null
        }

    private fun notifications(name: String?) =
        ProfileNotifications.entries.firstOrNull { it.name == name } ?: ProfileNotifications.ALL

    private fun face(field: String?) = field?.takeIf { it.isNotEmpty() }?.split(DIALS)
        ?.mapNotNull(DialSettingsCodec::decode)?.takeIf { it.size == DIAL_COUNT }

    private fun alarms(field: String?) = field?.takeIf { it.isNotEmpty() }?.let(AlarmScheduleCodec::decode)

    private const val WATCH_FIELDS = 8
    private val LEGACY_FIELDS = 8..10
}
