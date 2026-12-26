package io.github.jonassjoh.kronaby.android.notifications

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import io.github.jonassjoh.kronaby.core.notifications.HandTarget
import io.github.jonassjoh.kronaby.core.notifications.NotificationSettings
import io.github.jonassjoh.kronaby.core.notifications.QuietHours
import io.github.jonassjoh.kronaby.core.notifications.RuleScope
import io.github.jonassjoh.kronaby.core.notifications.TextFilter

/** Keep the existing app selections; forwarding remains opt-in after upgrading from draft-only UI. */
class NotificationSettingsStore internal constructor(
    private val apps: SharedPreferences,
    private val options: SharedPreferences,
) {
    constructor(context: Context) : this(
        context.getSharedPreferences("notification-drafts", Context.MODE_PRIVATE),
        context.getSharedPreferences("notification-options", Context.MODE_PRIVATE),
    )

    fun load(): NotificationSettings {
        val start = options.getInt("quiet.start", 22 * 60).takeIf { it in 0 until 1440 } ?: 22 * 60
        val end = options.getInt("quiet.end", 7 * 60).takeIf { it in 0 until 1440 && it != start }
            ?: ((start + 9 * 60) % 1440)
        val storedHands = decodeHands(options.getString("hands.v1", null))
        val storedPeople = decodePeople(options.getString("people.v1", null))
        val numbers = apps.all.mapNotNull { (key, value) ->
            (value as? Int)?.takeIf { key.isNotBlank() && it in NotificationSettings.NUMBER_RANGE }?.let { key to it }
        }.toMap()
        // An app has one number for both the pulses and the hour hand. Settings from before that carried them
        // apart: the pulses are the number, and an app that showed no hands goes on showing none.
        val handsOff = if (options.getBoolean("hands.number", false)) {
            options.getString("hands.off", null).orEmpty().lines().filter { it in numbers }.toSet()
        } else {
            numbers.keys.filter { it !in storedHands && storedPeople[it].isNullOrEmpty() }.toSet()
        }
        // Rules saved before they could be regular expressions are all plain text. Since then a rule is a regular
        // expression unless it is listed as plain text.
        val plainRules = decodePlainRules(options.getString("people.text.v1", null))
        val regexRules = if (options.getBoolean("people.regex", false)) {
            storedPeople.filterKeys { it in numbers }
                .mapValues { (app, rules) -> rules.keys - plainRules[app].orEmpty() }
                .filterValues { it.isNotEmpty() }
        } else {
            emptyMap()
        }
        val callRules = decodeCallRules(options.getString("calls.rules.v1", null))
        return NotificationSettings(
            enabled = options.getBoolean("enabled", false),
            apps = numbers,
            followPhoneDnd = options.getBoolean("follow_dnd", true),
            skipWhilePhoneInUse = options.getBoolean("skip_in_use", false),
            includeSilent = options.getBoolean("include_silent", false),
            callsEnabled = options.getBoolean("calls.enabled", false),
            callPulses = options.getInt("calls.pulses", 2).takeIf { it in NotificationSettings.PULSE_RANGE } ?: 2,
            hands = storedHands.mapNotNull { (app, target) ->
                val number = numbers[app] ?: return@mapNotNull null
                target.minute?.let { app to HandTarget(number, it) }
            }.toMap(),
            handsOff = handsOff,
            textFilters = decodeFilters(options.getString("filters.v1", null)),
            patterns = options.getString("patterns.v1", null).orEmpty().lines().mapNotNull { row ->
                row.split('\t').takeIf { it.size == 2 && it[0].isNotBlank() && it[1].isNotBlank() }?.let {
                    it[0] to
                        it[1]
                }
            }.toMap(),
            people = storedPeople.mapNotNull { (app, rules) ->
                val number = numbers[app] ?: return@mapNotNull null
                app to rules.mapValues { (_, target) -> HandTarget(number, target.minute) }
            }.toMap(),
            ruleScopes = decodeScopes(options.getString("people.scope.v1", null)),
            regexRules = regexRules,
            remindMinutes = options.getInt("remind.minutes", 0)
                .takeIf { it in NotificationSettings.REMIND_MINUTES_RANGE } ?: 0,
            remindTimes = options.getInt("remind.times", NotificationSettings.DEFAULT_REMIND_TIMES)
                .takeIf { it in NotificationSettings.REMIND_TIMES_RANGE } ?: NotificationSettings.DEFAULT_REMIND_TIMES,
            handSeconds = options.getInt("hands.seconds", NotificationSettings.DEFAULT_HAND_SECONDS)
                .takeIf { it in NotificationSettings.HAND_SECONDS_RANGE } ?: NotificationSettings.DEFAULT_HAND_SECONDS,
            pausedUntil = options.getLong("paused.until", 0).coerceAtLeast(0),
            callHourHand = options.getInt("calls.hour_hand", 0).coerceIn(NotificationSettings.CALL_HAND_RANGE),
            callMinuteHand = options.getInt("calls.minute_hand", 0).coerceIn(NotificationSettings.CALL_HAND_RANGE),
            callRules = callRules,
            // A call rule is a regular expression unless it is listed as plain text.
            callRegexRules = callRules.keys - options.getString("calls.rules.text.v1", null).orEmpty().lines().toSet(),
            quietHours = QuietHours(
                options.getBoolean("quiet.enabled", false),
                start,
                end,
                options.getInt("quiet.days", QuietHours.EVERY_DAY)
                    .takeIf { it in 0..QuietHours.EVERY_DAY && it and 1 == 0 } ?: QuietHours.EVERY_DAY,
            ),
        )
    }

    fun save(settings: NotificationSettings) {
        apps.edit {
            clear()
            settings.apps.forEach { (name, pulses) -> putInt(name, pulses) }
        }
        options.edit {
            putBoolean("enabled", settings.enabled)
            putBoolean("follow_dnd", settings.followPhoneDnd)
            putBoolean("skip_in_use", settings.skipWhilePhoneInUse)
            putBoolean("include_silent", settings.includeSilent)
            putBoolean("calls.enabled", settings.callsEnabled)
            putInt("calls.pulses", settings.callPulses)
            putBoolean("quiet.enabled", settings.quietHours.enabled)
            putInt("quiet.start", settings.quietHours.startMinute)
            putInt("quiet.end", settings.quietHours.endMinute)
            putInt("quiet.days", settings.quietHours.weekdayMask)
            putBoolean("hands.number", true)
            putString("hands.off", settings.handsOff.filter { it in settings.apps }.joinToString("\n"))
            // The hour written with every entry is the app's number; only the minute is the entry's own.
            putString(
                "hands.v1",
                settings.apps.entries.mapNotNull { (app, number) ->
                    settings.hands[app]?.minute?.let { line(app, HandTarget(number, it)) }
                }.joinToString("\n"),
            )
            putString(
                "people.v1",
                settings.people.entries.flatMap { (app, names) ->
                    val number = settings.apps[app] ?: return@flatMap emptyList()
                    NotificationSettings.sorted(names).map { (name, target) ->
                        "$app\t${line(name, HandTarget(number, target.minute))}"
                    }
                }.joinToString("\n"),
            )
            putBoolean("people.regex", true)
            putString(
                "people.text.v1",
                settings.people.entries.flatMap { (app, rules) ->
                    val expressions = settings.regexRules[app].orEmpty()
                    rules.keys.filter { it !in expressions }.map { "$app\t${clean(it)}" }
                }.joinToString("\n"),
            )
            putString(
                "people.scope.v1",
                settings.ruleScopes.entries.flatMap { (app, scopes) ->
                    val rules = settings.people[app].orEmpty()
                    scopes.filter { (rule, scope) -> rule in rules && scope != RuleScope.BOTH }
                        .map { (rule, scope) -> "$app\t${clean(rule)}\t${scope.name}" }
                }.joinToString("\n"),
            )
            putInt("hands.seconds", settings.handSeconds)
            putLong("paused.until", settings.pausedUntil)
            putInt("calls.hour_hand", settings.callHourHand)
            putInt("calls.minute_hand", settings.callMinuteHand)
            putString(
                "calls.rules.v1",
                NotificationSettings.sortedCallRules(settings.callRules).entries
                    .joinToString("\n") { (rule, minute) -> "${clean(rule)}\t$minute" },
            )
            putString(
                "calls.rules.text.v1",
                settings.callRules.keys.filter { it !in settings.callRegexRules }.joinToString("\n") { clean(it) },
            )
            putInt("remind.minutes", settings.remindMinutes)
            putInt("remind.times", settings.remindTimes)
            putString("patterns.v1", settings.patterns.entries.joinToString("\n") { (app, p) -> "$app\t${clean(p)}" })
            putString(
                "filters.v1",
                settings.textFilters.filterValues { !it.empty }.entries.joinToString("\n") { (app, filter) ->
                    "$app\t${filter.include.joinToString(",") {
                        clean(it)
                    }}\t${filter.exclude.joinToString(",") { clean(it) }}"
                },
            )
        }
    }

    // One rule per line, tab-separated: "key<TAB>hour,minute" (0 = unset). Invalid lines are dropped, never fatal.
    private fun line(key: String, target: HandTarget): String =
        "${clean(key)}\t${target.hour ?: 0},${target.minute ?: 0}"

    // Everything that ends a line when the rows are read back (lines() also splits on a carriage return).
    private fun clean(text: String): String = text.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim()

    private fun target(text: String): HandTarget? = runCatching {
        val (hour, minute) = text.split(',').map { it.trim().toInt() }
        HandTarget.of(hour.takeIf { it != 0 }, minute.takeIf { it != 0 })
    }.getOrNull()

    private fun decodeHands(text: String?): Map<String, HandTarget> = text.orEmpty().lines().mapNotNull { row ->
        val parts = row.split('\t')
        if (parts.size != 2 || parts[0].isBlank()) return@mapNotNull null
        target(parts[1])?.let { parts[0] to it }
    }.toMap()

    private fun decodeScopes(text: String?): Map<String, Map<String, RuleScope>> =
        text.orEmpty().lines().mapNotNull { row ->
            val parts = row.split('\t')
            if (parts.size != 3 || parts[0].isBlank() || parts[1].isBlank()) return@mapNotNull null
            RuleScope.entries.firstOrNull { it.name == parts[2] }?.let { Triple(parts[0], parts[1], it) }
        }.groupBy({ it.first }, { it.second to it.third }).mapValues { it.value.toMap() }

    // "package<TAB>rule" per line: the rules that are plain text.
    private fun decodePlainRules(text: String?): Map<String, Set<String>> = text.orEmpty().lines().mapNotNull { row ->
        val parts = row.split('\t')
        if (parts.size != 2 || parts[0].isBlank() || parts[1].isBlank()) null else parts[0] to parts[1]
    }.groupBy({ it.first }, { it.second }).mapValues { it.value.toSet() }

    private fun decodePeople(text: String?): Map<String, Map<String, HandTarget>> =
        text.orEmpty().lines().mapNotNull { row ->
            val parts = row.split('\t')
            if (parts.size != 3 || parts[0].isBlank() || parts[1].isBlank()) return@mapNotNull null
            target(parts[2])?.let { Triple(parts[0], parts[1], it) }
        }.groupBy({ it.first }, { it.second to it.third }).mapValues { it.value.toMap() }

    // "rule<TAB>minute" per line.
    private fun decodeCallRules(text: String?): Map<String, Int> = text.orEmpty().lines().mapNotNull { row ->
        val parts = row.split('\t')
        if (parts.size != 2 || parts[0].isBlank()) return@mapNotNull null
        parts[1].toIntOrNull()?.takeIf { it in HandTarget.NUMBERS }?.let { parts[0] to it }
    }.toMap()

    // "package<TAB>include,words<TAB>exclude,words" per line.
    private fun decodeFilters(text: String?): Map<String, TextFilter> = text.orEmpty().lines().mapNotNull { row ->
        val parts = row.split('\t')
        if (parts.size != 3 || parts[0].isBlank()) return@mapNotNull null
        TextFilter(TextFilter.words(parts[1]), TextFilter.words(parts[2])).takeIf { !it.empty }?.let { parts[0] to it }
    }.toMap()
}
