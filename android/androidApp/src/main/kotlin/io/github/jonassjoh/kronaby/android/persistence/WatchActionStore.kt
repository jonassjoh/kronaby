package io.github.jonassjoh.kronaby.android.persistence

import android.content.Context
import android.content.SharedPreferences
import io.github.jonassjoh.kronaby.android.modules.ModuleMigration
import io.github.jonassjoh.kronaby.core.actions.ActionAssignment
import io.github.jonassjoh.kronaby.core.actions.ActionTrigger
import io.github.jonassjoh.kronaby.core.actions.ModuleEnablement
import io.github.jonassjoh.kronaby.core.actions.WatchAction
import io.github.jonassjoh.kronaby.core.actions.nextModuleCopy
import io.github.jonassjoh.kronaby.core.profiles.ProfilePart
import java.security.MessageDigest

/** Local per-watch preferences; no raw Bluetooth address or assumed active connection is persisted. */
class WatchActionStore internal constructor(
    private val preferences: SharedPreferences,
    private val prefix: String = "",
) : ModulePreferences {
    constructor(context: Context, deviceKey: String) : this(
        context.getSharedPreferences("actions-${digest(deviceKey)}", Context.MODE_PRIVATE),
    )

    fun assignments(): List<ActionAssignment> {
        val entries = if (preferences.contains(ASSIGNMENTS)) {
            preferences.getStringSet(ASSIGNMENTS, emptySet()).orEmpty()
        } else {
            null
        }
        val assignments = AssignmentCodec.load(
            entries,
            preferences.getString(TRIGGER_BUTTON, null),
            preferences.getString(TRIGGER_GESTURE, null),
            preferences.getString(ACTION, null),
        )
        if (entries == null) saveAssignments(assignments)
        return assignments
    }

    fun saveAssignments(assignments: List<ActionAssignment>) = preferences.edit()
        .putStringSet(ASSIGNMENTS, AssignmentCodec.encode(assignments))
        .remove(TRIGGER_BUTTON).remove(TRIGGER_GESTURE).remove(ACTION).apply()

    // Button profiles and the active one, per watch.
    fun profiles(): List<io.github.jonassjoh.kronaby.core.profiles.ButtonProfile> =
        ProfileCodec.decode(preferences.getString(PROFILES, "").orEmpty())

    fun saveProfiles(
        profiles: List<io.github.jonassjoh.kronaby.core.profiles.ButtonProfile>,
        active: io.github.jonassjoh.kronaby.core.profiles.ActiveProfiles,
    ) {
        // Every button is stored by itself; ACTIVE_PROFILE (one profile for all buttons) is only read from older
        // saves.
        preferences.edit().putString(PROFILES, ProfileCodec.encode(profiles))
            .putString(ACTIVE_BUTTON_PROFILES, ProfileCodec.encodeActiveButtons(active))
            .remove(ACTIVE_PROFILE).apply()
    }

    fun activeProfiles() = io.github.jonassjoh.kronaby.core.profiles.ActiveProfiles.of(
        preferences.getString(ACTIVE_PROFILE, null),
        ProfileCodec.decodeActiveButtons(preferences.getString(ACTIVE_BUTTON_PROFILES, "").orEmpty()),
    )

    /** The parts that stay as they are when a watch profile is put in use. */
    fun sharedParts(): Set<ProfilePart> = preferences.getString(SHARED_PARTS, null)?.split(',')
        ?.mapNotNull { name -> ProfilePart.entries.firstOrNull { it.name == name } }?.toSet()
        ?: ProfilePart.SHARED_BY_DEFAULT

    fun saveSharedParts(parts: Set<ProfilePart>) =
        preferences.edit().putString(SHARED_PARTS, parts.joinToString(",") { it.name }).apply()

    /** The watch profile whose watch face (or alarms) the watch has now. */
    fun partOwner(part: ProfilePart): String? = preferences.getString(PART_OWNER + part.name, null)

    fun savePartOwner(part: ProfilePart, owner: String?) = preferences.edit().apply {
        if (owner == null) remove(PART_OWNER + part.name) else putString(PART_OWNER + part.name, owner)
    }.apply()

    // Watch profiles and the one in use. Before there were any, the rules of older pusher profiles become them.
    fun watchProfiles(): List<io.github.jonassjoh.kronaby.core.profiles.WatchProfile> =
        if (preferences.contains(WATCH_PROFILES)) {
            ProfileCodec.decodeWatch(preferences.getString(WATCH_PROFILES, "").orEmpty())
        } else {
            ProfileCodec.decodeLegacyWatchProfiles(preferences.getString(PROFILES, "").orEmpty())
        }

    // The automatic rule result last dealt with; absent before the first check, empty when no rule held.
    fun ruleResultSaved(): Boolean = preferences.contains(RULE_RESULT)

    fun ruleResult(): String? = preferences.getString(RULE_RESULT, "")?.ifEmpty { null }

    fun saveRuleResult(result: String?) = preferences.edit().putString(RULE_RESULT, result.orEmpty()).apply()

    // Before there were watch profiles, the profile used on all buttons (its rules became a watch profile).
    fun activeWatchProfile(): String? = preferences.getString(
        if (preferences.contains(WATCH_PROFILES)) ACTIVE_WATCH_PROFILE else ACTIVE_PROFILE,
        null,
    )

    /**
     * Older Switch profile actions that pointed at a one-button profile switch that profile on its own button:
     * profiles no longer belong to one button, so the button is stored with the action.
     */
    fun migrateLegacyProfileSwitches() {
        val buttons = ProfileCodec.legacyButtons(preferences.getString(PROFILES, "").orEmpty())
        if (buttons.isEmpty()) return
        val edit = preferences.edit()
        preferences.all.keys.filter { it.endsWith(SWITCH_TARGET) }.forEach { key ->
            val button = buttons[preferences.getString(key, null)] ?: return@forEach
            val buttonKey = key.removeSuffix(SWITCH_TARGET) + SWITCH_BUTTON
            if (preferences.getString(buttonKey, "").isNullOrEmpty()) edit.putString(buttonKey, button.name)
        }
        edit.apply()
    }

    fun saveWatchProfiles(profiles: List<io.github.jonassjoh.kronaby.core.profiles.WatchProfile>, active: String?) {
        preferences.edit().putString(WATCH_PROFILES, ProfileCodec.encodeWatch(profiles)).apply {
            if (active == null) remove(ACTIVE_WATCH_PROFILE) else putString(ACTIVE_WATCH_PROFILE, active)
        }.apply()
    }

    // Actions kept on the same gesture in every profile.
    fun mirroredActions(): Set<WatchAction> = preferences.getStringSet(MIRRORED, emptySet()).orEmpty()
        .mapNotNull { runCatching { WatchAction.valueOf(it) }.getOrNull() }.toSet()

    fun saveMirroredActions(actions: Set<WatchAction>) =
        preferences.edit().putStringSet(MIRRORED, actions.map { it.name }.toSet()).apply()

    fun moduleEnablement(): ModuleEnablement {
        val disabled = preferences.getStringSet(DISABLED_MODULES, emptySet()).orEmpty()
        return ModuleEnablement(disabled.mapNotNull { runCatching { WatchAction.valueOf(it) }.getOrNull() }.toSet())
    }

    fun saveModuleConfiguration(
        assignments: List<ActionAssignment>,
        modules: ModuleEnablement,
        configuration: ModuleConfiguration = ModuleConfiguration {},
        action: WatchAction? = null,
    ) {
        val edit = preferences.edit()
            .putStringSet(ASSIGNMENTS, AssignmentCodec.encode(assignments))
            .putStringSet(DISABLED_MODULES, modules.disabled.map { it.name }.toSet())
            .remove(TRIGGER_BUTTON).remove(TRIGGER_GESTURE).remove(ACTION)
        configuration.writeTo(PreferenceWriter(edit, action?.let(::modulePrefix).orEmpty()))
        edit.apply()
    }

    override fun boolean(key: String, default: Boolean): Boolean = preferences.getBoolean(prefix + key, default)

    override fun integer(key: String, default: Int): Int = preferences.getInt(prefix + key, default)

    override fun string(key: String, default: String): String = preferences.getString(prefix + key, default) ?: default

    override fun edit(durable: Boolean, write: ModuleConfiguration) {
        val editor = preferences.edit()
        write.writeTo(PreferenceWriter(editor, prefix))
        if (durable) {
            check(editor.commit()) { "Could not save module recovery state" }
        } else {
            editor.apply()
        }
    }

    fun forModule(action: WatchAction): WatchActionStore = WatchActionStore(preferences, modulePrefix(action))

    /** User-given titles by action name. */
    fun titles(): Map<String, String> = preferences.all.mapNotNull { (key, value) ->
        (value as? String)?.takeIf { key.startsWith(TITLE) }?.let { key.removePrefix(TITLE) to it }
    }.toMap()

    fun saveTitle(action: WatchAction, title: String) = preferences.edit().apply {
        if (title.isBlank()) remove(TITLE + action.name) else putString(TITLE + action.name, title)
    }.apply()

    /**
     * Titles used to be kept per watch slot, shared by every watch saved in it. Once per watch, the slot's titles
     * of the actions this watch has become its own; the slot's are left as they are for its other watches. A watch
     * without any settings is new and has no titles yet.
     */
    fun adoptTitles(slotTitles: Map<String, String>) {
        if (preferences.getBoolean(TITLES_ADOPTED, false)) return
        val edit = preferences.edit().putBoolean(TITLES_ADOPTED, true)
        if (preferences.all.isNotEmpty()) {
            val copies = preferences.getStringSet(COPIED_MODULES, emptySet()).orEmpty()
            slotTitles.filter { (name, title) -> title.isNotBlank() && ('#' !in name || name in copies) }
                .forEach { (name, title) -> edit.putString(TITLE + name, title) }
        }
        edit.apply()
    }

    fun copies(): List<WatchAction> = preferences.getStringSet(COPIED_MODULES, emptySet()).orEmpty()
        .mapNotNull { runCatching { WatchAction.valueOf(it) }.getOrNull() }
        .filter { it.number > 1 }.sortedWith(compareBy({ it.base.name }, { it.number }))

    /** Retired catalogue entries must not leave bindings or copies that the runtime cannot construct. */
    fun removeUnavailableModules(installed: Set<WatchAction>) {
        require(installed.all { it.number == 1 })
        val bindings = assignments()
        val copies = copies()
        val disabled = moduleEnablement().disabled
        val removedCopies = copies.filter { it.base !in installed }
        if (bindings.all { it.action.base in installed } && removedCopies.isEmpty() &&
            disabled.all { it.base in installed }
        ) {
            return
        }
        val edit = preferences.edit()
        removedCopies.forEach { copy ->
            preferences.all.keys.filter { it.startsWith(modulePrefix(copy)) }.forEach(edit::remove)
        }
        edit.putStringSet(ASSIGNMENTS, AssignmentCodec.encode(bindings.filter { it.action.base in installed }))
        edit.putStringSet(COPIED_MODULES, copies.filter { it.base in installed }.map { it.name }.toSet())
        edit.putStringSet(DISABLED_MODULES, disabled.filter { it.base in installed }.map { it.name }.toSet())
        check(edit.commit()) { "Could not remove unavailable modules" }
    }

    /** [reserved]: identities a macro still lists although their copy is gone; a new copy must not take them. */
    fun addCopy(
        action: WatchAction,
        configuration: ModuleConfiguration = ModuleConfiguration {},
        triggers: Set<ActionTrigger> = emptySet(),
        reserved: Collection<WatchAction> = emptyList(),
    ): WatchAction {
        val copies = copies()
        val next = nextModuleCopy(action, copies + reserved)
        val edit = preferences.edit()
        preferences.all.keys.filter { it.startsWith(modulePrefix(next)) }.forEach(edit::remove)
        edit.putStringSet(COPIED_MODULES, (copies + next).map { it.name }.toSet())
        val assignments = assignments().map { binding ->
            if (binding.action == action && binding.trigger in triggers) binding.copy(action = next) else binding
        }
        edit.putStringSet(ASSIGNMENTS, AssignmentCodec.encode(assignments))
        edit.putStringSet(
            DISABLED_MODULES,
            preferences.getStringSet(DISABLED_MODULES, emptySet()).orEmpty() - next.name,
        )
        configuration.writeTo(PreferenceWriter(edit, modulePrefix(next)))
        check(edit.commit()) { "Could not create module copy" }
        return next
    }

    fun removeCopy(action: WatchAction) {
        require(action.number > 1)
        val edit = preferences.edit()
        preferences.all.keys.filter { it.startsWith(modulePrefix(action)) }.forEach(edit::remove)
        edit.putStringSet(MIRRORED, preferences.getStringSet(MIRRORED, emptySet()).orEmpty() - action.name)
        edit.putStringSet(COPIED_MODULES, copies().filterNot { it == action }.map { it.name }.toSet())
        edit.putStringSet(ASSIGNMENTS, AssignmentCodec.encode(assignments().filterNot { it.action == action }))
        edit.putStringSet(
            DISABLED_MODULES,
            preferences.getStringSet(DISABLED_MODULES, emptySet()).orEmpty() - action.name,
        )
        check(edit.commit()) { "Could not remove module copy" }
    }

    /** A copy's own settings, to bring it back with [restoreCopy] after [removeCopy]. */
    fun copySettings(action: WatchAction): Map<String, Any?> {
        require(action.number > 1)
        return preferences.all.filterKeys { it.startsWith(modulePrefix(action)) }
    }

    /** Puts a removed copy back under its old identity; its pushers are assigned by the caller. */
    fun restoreCopy(action: WatchAction, settings: Map<String, Any?>, enabled: Boolean) {
        require(action.number > 1 && action !in copies())
        val edit = preferences.edit()
        preferences.all.keys.filter { it.startsWith(modulePrefix(action)) }.forEach(edit::remove)
        settings.filterKeys { it.startsWith(modulePrefix(action)) }.forEach { (key, value) ->
            when (value) {
                is Boolean -> edit.putBoolean(key, value)
                is Int -> edit.putInt(key, value)
                is Long -> edit.putLong(key, value)
                is Float -> edit.putFloat(key, value)
                is String -> edit.putString(key, value)
                is Set<*> -> edit.putStringSet(key, value.map { it.toString() }.toSet())
            }
        }
        edit.putStringSet(COPIED_MODULES, (copies() + action).map { it.name }.toSet())
        val disabled = preferences.getStringSet(DISABLED_MODULES, emptySet()).orEmpty()
        edit.putStringSet(DISABLED_MODULES, if (enabled) disabled - action.name else disabled + action.name)
        check(edit.commit()) { "Could not restore module copy" }
    }

    fun migrateCopies(action: WatchAction, migration: ModuleMigration) {
        val marker = "modules.instances.v1.${action.name}"
        if (preferences.getBoolean(marker, false)) return
        val edit = preferences.edit()
        val copies = copies().toMutableList()
        var bindings = assignments()
        val disabled = preferences.getStringSet(DISABLED_MODULES, emptySet()).orEmpty().toMutableSet()
        migration.copies.forEach { source ->
            val next = nextModuleCopy(action, copies)
            copies += next
            if (action.name in disabled) disabled += next.name
            preferences.all.keys.filter { it.startsWith(modulePrefix(next)) }.forEach(edit::remove)
            source.configuration.writeTo(PreferenceWriter(edit, modulePrefix(next)))
            bindings = bindings.map { binding ->
                if (binding.action == action &&
                    binding.trigger in source.triggers
                ) {
                    binding.copy(action = next)
                } else {
                    binding
                }
            }
        }
        migration.obsoleteKeys.forEach(edit::remove)
        edit.putStringSet(COPIED_MODULES, copies.map { it.name }.toSet())
        edit.putStringSet(ASSIGNMENTS, AssignmentCodec.encode(bindings))
        edit.putStringSet(DISABLED_MODULES, disabled)
        edit.putBoolean(marker, true)
        check(edit.commit()) { "Could not migrate module settings" }
    }

    private fun modulePrefix(action: WatchAction): String = if (action.number == 1) "" else "copy.${action.name}."

    private class PreferenceWriter(private val editor: SharedPreferences.Editor, private val prefix: String = "") :
        ModulePreferenceWriter {
        override fun string(key: String, value: String) {
            editor.putString(prefix + key, value)
        }
        override fun boolean(key: String, value: Boolean) {
            editor.putBoolean(prefix + key, value)
        }

        override fun integer(key: String, value: Int) {
            editor.putInt(prefix + key, value)
        }
    }

    internal companion object {
        private const val PROFILES = "profiles.v1"
        private const val ACTIVE_PROFILE = "profiles.active"
        private const val ACTIVE_BUTTON_PROFILES = "profiles.active.buttons"
        private const val SHARED_PARTS = "profiles.shared"
        private const val PART_OWNER = "profiles.owner."
        private const val MIRRORED = "profiles.mirrored"
        private const val WATCH_PROFILES = "watch_profiles.v1"
        private const val ACTIVE_WATCH_PROFILE = "watch_profiles.active"
        private const val RULE_RESULT = "watch_profiles.rule_result"
        private const val SWITCH_TARGET = "switch_profile.target"
        private const val SWITCH_BUTTON = "switch_profile.button"
        private const val TITLE = "title."
        private const val TITLES_ADOPTED = "titles.adopted"

        /**
         * Replaces one watch's settings with another's: buttons, profiles, modules, dials. What describes the
         * target watch itself stays as it is ([KEPT]).
         */
        fun copy(context: Context, fromKey: String, toKey: String): Boolean {
            if (digest(fromKey) == digest(toKey)) return false
            return copy(
                context.getSharedPreferences("actions-${digest(fromKey)}", Context.MODE_PRIVATE),
                context.getSharedPreferences("actions-${digest(toKey)}", Context.MODE_PRIVATE),
            )
        }

        fun copy(from: SharedPreferences, target: SharedPreferences): Boolean {
            val source = from.all
            if (source.isEmpty()) return false
            fun kept(key: String) = KEPT.any { it in key }
            val edit = target.edit()
            target.all.keys.filterNot(::kept).forEach(edit::remove)
            source.filterKeys { !kept(it) }.forEach { (key, value) ->
                when (value) {
                    is Boolean -> edit.putBoolean(key, value)
                    is Int -> edit.putInt(key, value)
                    is Long -> edit.putLong(key, value)
                    is Float -> edit.putFloat(key, value)
                    is String -> edit.putString(key, value)
                    is Set<*> -> edit.putStringSet(key, value.map { it.toString() }.toSet())
                }
            }
            // The copied actions come with the source's titles (or none); the target slot's older ones are not theirs.
            edit.putBoolean(TITLES_ADOPTED, true)
            return edit.commit()
        }

        // What describes the target watch itself: the face last shown, its activity (step readings, goal and how
        // they are collected), the place the watch was lost or a bookmark captured, habit history, the tally count
        // and its display marker, the pusher mode last written for the camera, and the schedules, which are stored
        // as what the watch was last sent.
        private val KEPT = listOf(
            "dial.shown", "activity.", "lost-watch.place", "location.bookmark", "habit.history", "tally.value",
            "display.restore_time", "camera.", "schedule.",
        )

        fun digest(deviceKey: String): String = MessageDigest.getInstance("SHA-256").digest(deviceKey.toByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }

        const val TRIGGER_BUTTON = "trigger.button"
        const val TRIGGER_GESTURE = "trigger.gesture"
        const val ACTION = "action"
        const val ASSIGNMENTS = "assignments.v2"
        const val COPIED_MODULES = "modules.copies.v1"
        const val DISABLED_MODULES = "modules.disabled.v1"
    }
}
