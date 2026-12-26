package io.github.jonassjoh.kronaby.core.profiles

import io.github.jonassjoh.kronaby.core.actions.ActionAssignment
import io.github.jonassjoh.kronaby.core.actions.WatchAction
import io.github.jonassjoh.kronaby.core.dial.DialSettings
import io.github.jonassjoh.kronaby.core.dial.HandAngles
import io.github.jonassjoh.kronaby.core.protocol.WatchButton
import io.github.jonassjoh.kronaby.core.schedules.WeeklyAlarm
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Where a profile applies: a saved place and a radius around it. */
data class ProfilePlace(val latitude: Double, val longitude: Double, val radiusMeters: Int = DEFAULT_RADIUS) {
    fun contains(latitude: Double, longitude: Double): Boolean = distanceMeters(latitude, longitude) <= radiusMeters

    fun distanceMeters(latitude: Double, longitude: Double): Double {
        val phi1 = Math.toRadians(this.latitude)
        val phi2 = Math.toRadians(latitude)
        val dPhi = Math.toRadians(latitude - this.latitude)
        val dLambda = Math.toRadians(longitude - this.longitude)
        val a = sin(dPhi / 2).pow(2) + cos(phi1) * cos(phi2) * sin(dLambda / 2).pow(2)
        return 2 * EARTH_RADIUS_METERS * asin(sqrt(a))
    }

    companion object {
        const val DEFAULT_RADIUS = 200
        private const val EARTH_RADIUS_METERS = 6_371_000.0
    }
}

/** What reaches the watch while a profile applies. */
enum class ProfileNotifications { ALL, CALLS_ONLY, NONE }

/**
 * What a watch profile can bring along besides its pushers. A part that is shared by all watch profiles stays as it
 * is when a watch profile is put in use; otherwise every watch profile keeps its own.
 */
enum class ProfilePart {
    WATCH_FACE,
    ALARMS,
    ;

    companion object {
        /** Watch face and alarms are the same in every watch profile unless chosen otherwise. */
        val SHARED_BY_DEFAULT = setOf(WATCH_FACE, ALARMS)
    }
}

/**
 * A named set of gestures for the three pushers. Each pusher uses one profile at a time ([ActiveProfiles]), so one
 * pusher can switch to another profile while the others stay.
 */
data class ButtonProfile(val name: String, val assignments: List<ActionAssignment>) {
    /** This profile's gestures on [button]. */
    fun on(button: WatchButton): List<ActionAssignment> = assignments.filter { it.trigger.button == button }
}

/**
 * Settings for the whole watch: the pusher profile each pusher gets (a pusher left out keeps its current one), what
 * reaches the watch, and when it switches in by itself, with a time window and/or a place. When watch face or alarms
 * are not shared by all watch profiles it also holds its own.
 */
data class WatchProfile(
    val name: String,
    val pushers: Map<WatchButton, String> = emptyMap(),
    val notifications: ProfileNotifications = ProfileNotifications.ALL,
    // ISO weekday bits 1–7 (Mon–Sun); 0 = no time rule.
    val days: Int = 0,
    val startMinute: Int = 8 * 60,
    val endMinute: Int = 17 * 60,
    val place: ProfilePlace? = null,
    // What the three dials show and the watch alarms, when these are not shared by all watch profiles. Null = not
    // saved yet: the profile takes over what the watch has when it is first put in use.
    val face: List<DialSettings>? = null,
    val alarms: List<WeeklyAlarm>? = null,
) {
    val automatic: Boolean get() = days != 0 || place != null

    /**
     * True when every rule that is set holds. An overnight window (end before start) belongs to the day it starts
     * on. The same start and end are 24 hours from the start: the two time pickers have no other way to say "the
     * whole day", and a window that never holds is of no use.
     * [here] is the phone's last known position, if any; a place rule never matches without it.
     */
    fun matches(minuteOfDay: Int, isoDayOfWeek: Int, here: Pair<Double, Double>?): Boolean {
        if (!automatic) return false
        if (days != 0) {
            val overnight = endMinute <= startMinute
            val startDay = if (overnight && minuteOfDay < endMinute) {
                if (isoDayOfWeek == 1) 7 else isoDayOfWeek - 1
            } else {
                isoDayOfWeek
            }
            if (days and (1 shl startDay) == 0) return false
            val inside = if (overnight) {
                minuteOfDay >= startMinute || minuteOfDay < endMinute
            } else {
                minuteOfDay in startMinute until endMinute
            }
            if (!inside) return false
        }
        if (place != null && (here == null || !place.contains(here.first, here.second))) return false
        return true
    }
}

object ProfileSelection {
    /** The first automatic watch profile whose rules hold, in list order; null keeps the current one. */
    fun select(profiles: List<WatchProfile>, minuteOfDay: Int, isoDayOfWeek: Int, here: Pair<Double, Double>?) =
        profiles.firstOrNull { it.matches(minuteOfDay, isoDayOfWeek, here) }
}

/**
 * When the automatic check puts a watch profile in use: only when the rule result has changed since it was last
 * dealt with, so a choice by hand (of a watch profile or of a pusher profile) stays until then. [saved] keeps the
 * last result across restarts.
 */
class AutomaticSwitch(private val saved: (String?) -> Unit = {}) {
    private var checked = false
    private var last: String? = null

    /** The result dealt with before a restart. */
    fun restore(result: String?) {
        checked = true
        last = result
    }

    /**
     * True when [match] (the watch profile whose rules hold, if any) should be put in use now. On the first check
     * after a start a result that is already in use ([inUse]) is left as it is.
     */
    fun due(match: String?, inUse: String?): Boolean {
        if (checked && match == last) return false
        if (match == null || (!checked && match == inUse)) {
            settle(match)
            return false
        }
        return true
    }

    /** The rule result [result] is dealt with: applied, or overruled by a choice by hand. */
    fun settle(result: String?) {
        val changed = !checked || last != result
        checked = true
        last = result
        if (changed) saved(result)
    }

    fun reset() {
        checked = false
        last = null
    }
}

/** The profile each button uses; a button without one keeps its gestures but saves them nowhere. */
data class ActiveProfiles(val buttons: Map<WatchButton, String> = emptyMap()) {
    fun of(button: WatchButton): String? = buttons[button]

    /** The profile on every button, or null when the buttons use different ones (or none). */
    val all: String?
        get() = buttons[WatchButton.TOP]?.takeIf { name -> WatchButton.entries.all { buttons[it] == name } }

    fun uses(name: String): Boolean = name in buttons.values

    fun usedOn(name: String): List<WatchButton> = WatchButton.entries.filter { buttons[it] == name }

    fun without(name: String): ActiveProfiles = ActiveProfiles(buttons.filterValues { it != name })

    companion object {
        fun everywhere(name: String) = ActiveProfiles(WatchButton.entries.associateWith { name })

        /** Older saves: one profile for all buttons, then one-button profiles on top of it. */
        fun of(all: String?, buttons: Map<WatchButton, String>) = ActiveProfiles(
            WatchButton.entries.mapNotNull { button -> (buttons[button] ?: all)?.let { button to it } }.toMap(),
        )
    }
}

/** What [ProfileSwitch.part] asks for: [write] goes to the watch, [store] into the watch profile in use. */
data class PartStep<T : Any>(val owner: String?, val write: T? = null, val store: T? = null)

/** Switching profiles, by hand or from a watch button. */
object ProfileSwitch {
    /** The profile after [active] in list order, wrapping around; null when there is no other profile. */
    fun next(names: List<String>, active: String?): String? =
        names.getOrNull((names.indexOf(active) + 1) % names.size.coerceAtLeast(1))?.takeIf { it != active }

    /** The buttons after putting [profile] on [button] (null = on all buttons); the other buttons stay. */
    fun apply(profile: ButtonProfile, current: List<ActionAssignment>, button: WatchButton? = null) =
        if (button == null) {
            profile.assignments
        } else {
            current.filter { it.trigger.button != button } + profile.on(button)
        }

    /**
     * Puts each [mirrored] action's current gestures into every profile, replacing what a profile has on those
     * gestures; a mirrored action that is on no gesture now leaves every profile.
     */
    fun mirror(
        profiles: List<ButtonProfile>,
        current: List<ActionAssignment>,
        mirrored: Set<WatchAction>,
    ): List<ButtonProfile> {
        if (mirrored.isEmpty()) return profiles
        val own = current.filter { it.action in mirrored }
        val triggers = own.map { it.trigger }.toSet()
        return profiles.map { profile ->
            profile.copy(
                assignments = profile.assignments.filterNot { it.action in mirrored || it.trigger in triggers } + own,
            )
        }
    }

    /**
     * The pushers after [watch]: each pusher it names gets that pusher profile, the others keep theirs. A pusher
     * profile that no longer exists leaves its pusher as it is.
     */
    fun applyWatch(
        watch: WatchProfile,
        profiles: List<ButtonProfile>,
        current: List<ActionAssignment>,
        active: ActiveProfiles,
    ): Pair<List<ActionAssignment>, ActiveProfiles> = WatchButton.entries.fold(current to active) {
            (now, using),
            button,
        ->
        val profile = watch.pushers[button]?.let { name -> profiles.firstOrNull { it.name == name } }
            ?: return@fold now to using
        apply(profile, now, button) to activate(using, profile.name, button)
    }

    /**
     * One step of keeping a part that is not shared (watch face, alarms) in step with the watch profile in use.
     * [owner] is the watch profile whose part the watch has now, [saved] what the one in use holds and [live] what
     * the watch has. The profile's part is written when another profile's is on the watch; once it is there,
     * changes on the watch are saved back into the profile. A profile without a saved part takes over what the
     * watch has. [edited]: what the watch has changed while the profile's own was still waiting to be written (the
     * watch was busy); that change wins and is saved into the profile instead. [requested]: what the watch has is
     * something asked of it earlier for another profile that has only now landed (the switch was taken back or moved
     * on); it is replaced by the profile's own instead of being saved into it.
     */
    fun <T : Any> part(
        active: String?,
        owner: String?,
        saved: T?,
        live: T,
        edited: Boolean = false,
        requested: Boolean = false,
    ): PartStep<T> = when {
        active == null -> PartStep(null)
        owner == active && requested && saved != null && live != saved -> PartStep(active, write = saved)
        owner == active -> PartStep(active, store = live.takeIf { it != saved })
        saved == null -> PartStep(active, store = live)
        saved == live -> PartStep(active)
        edited -> PartStep(active, store = live)
        else -> PartStep(owner, write = saved)
    }

    fun activate(active: ActiveProfiles, name: String, button: WatchButton?): ActiveProfiles =
        if (button == null) ActiveProfiles.everywhere(name) else ActiveProfiles(active.buttons + (button to name))

    /**
     * Keeps the profiles in use in step with button edits, so switching back restores them: each button's gestures
     * are saved into the profile that button uses; the profile keeps what it holds for buttons that use another.
     */
    fun follow(
        profiles: List<ButtonProfile>,
        active: ActiveProfiles,
        current: List<ActionAssignment>,
    ): List<ButtonProfile> = profiles.map { profile ->
        val mine = active.usedOn(profile.name).toSet()
        if (mine.isEmpty()) {
            profile
        } else {
            profile.copy(
                assignments = profile.assignments.filter { it.trigger.button !in mine } +
                    current.filter { it.trigger.button in mine },
            )
        }
    }

    /**
     * Confirmation of a switch on one button on the main hands: the hour hand points to the button (2 top, 3 crown,
     * 4 bottom, where the pushers sit on the case), the minute hand to the hour mark of the profile's place in the
     * list (12 for the twelfth).
     */
    fun hands(button: WatchButton, position: Int): HandAngles {
        val hour = when (button) {
            WatchButton.TOP -> 2
            WatchButton.CROWN -> 3
            WatchButton.BOTTOM -> 4
        }
        return HandAngles(hour * DEGREES_PER_HOUR, position.coerceAtLeast(1) % 12 * DEGREES_PER_HOUR)
    }

    private const val DEGREES_PER_HOUR = 30
}
