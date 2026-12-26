package io.github.jonassjoh.kronaby.core.notifications

import com.google.re2j.Pattern
import io.github.jonassjoh.kronaby.core.dial.HandAngles
import io.github.jonassjoh.kronaby.core.protocol.WatchProtocol

/**
 * Where the main hands point after a notification: dial numbers 1–12 for the hour and the minute hand.
 * A null hand points to 12. The hour is the app's number, the minute hand tells its rules apart.
 */
data class HandTarget(val hour: Int? = null, val minute: Int? = null) {
    init {
        require(hour == null || hour in NUMBERS)
        require(minute == null || minute in NUMBERS)
        require(hour != null || minute != null)
    }

    fun angles(): HandAngles = HandAngles(((hour ?: 12) % 12) * DEGREES, ((minute ?: 12) % 12) * DEGREES)

    companion object {
        val NUMBERS = 1..12
        private const val DEGREES = 30

        fun of(hour: Int?, minute: Int?): HandTarget? =
            if (hour == null && minute == null) null else HandTarget(hour, minute)
    }
}

data class QuietHours(
    val enabled: Boolean = false,
    val startMinute: Int = 22 * 60,
    val endMinute: Int = 7 * 60,
    val weekdayMask: Int = EVERY_DAY,
) {
    init {
        require(startMinute in 0 until 1440 && endMinute in 0 until 1440)
        require(startMinute != endMinute)
        require(weekdayMask in 0..EVERY_DAY && weekdayMask and 1 == 0)
    }

    /** ISO weekday bits 1–7 select the day a quiet period starts, including overnight periods. */
    fun contains(minute: Int, isoDayOfWeek: Int): Boolean {
        require(minute in 0 until 1440)
        require(isoDayOfWeek in 1..7)
        if (!enabled) return false
        val startDay = if (startMinute > endMinute && minute < endMinute) {
            if (isoDayOfWeek == 1) 7 else isoDayOfWeek - 1
        } else {
            isoDayOfWeek
        }
        if (weekdayMask and (1 shl startDay) == 0) return false
        return if (startMinute < endMinute) {
            minute in startMinute until endMinute
        } else {
            minute >= startMinute || minute < endMinute
        }
    }

    companion object {
        const val EVERY_DAY = 254
    }
}

/**
 * Per-app text filter. A notification is forwarded only if its title or text contains one of [include]
 * (when set) and none of [exclude]. Case-insensitive substring match.
 */
data class TextFilter(val include: List<String> = emptyList(), val exclude: List<String> = emptyList()) {
    val empty: Boolean get() = include.isEmpty() && exclude.isEmpty()

    fun allows(text: String): Boolean {
        val haystack = text.lowercase()
        if (exclude.any { haystack.contains(it.lowercase()) }) return false
        return include.isEmpty() || include.any { haystack.contains(it.lowercase()) }
    }

    companion object {
        fun words(text: String): List<String> = text.split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    }
}

/** Where a rule's regular expression is looked for: the names (sender, chat, account line), the text, or both. */
enum class RuleScope { BOTH, NAME, TEXT }

data class NotificationSettings(
    val enabled: Boolean = false,
    // The app's number 1–12: the hour hand points to it and the watch pulses that many times.
    val apps: Map<String, Int> = emptyMap(),
    val followPhoneDnd: Boolean = true,
    // Nothing is forwarded while the phone's screen is on and unlocked: the user is looking at it already.
    val skipWhilePhoneInUse: Boolean = false,
    val includeSilent: Boolean = false,
    val quietHours: QuietHours = QuietHours(),
    val callsEnabled: Boolean = false,
    val callPulses: Int = 2,
    // Only the minute of an app's own entry and of its rules is used; the hour is always the app's number.
    val hands: Map<String, HandTarget> = emptyMap(),
    // Apps that only pulse: their notifications leave the hands on the time.
    val handsOff: Set<String> = emptySet(),
    // Rules per app: a name or word found in the notification moves the minute hand.
    val people: Map<String, Map<String, HandTarget>> = emptyMap(),
    // Per app and rule; a rule without an entry looks in both.
    val ruleScopes: Map<String, Map<String, RuleScope>> = emptyMap(),
    // Per app, the rules read as regular expressions; every other rule is plain text.
    val regexRules: Map<String, Set<String>> = emptyMap(),
    val handSeconds: Int = DEFAULT_HAND_SECONDS,
    val textFilters: Map<String, TextFilter> = emptyMap(),
    // Per-app vibration pattern (preset name or "on,off,on" ms); replaces the plain pulses when set.
    val patterns: Map<String, String> = emptyMap(),
    // A forwarded notification that stays unread on the phone vibrates again every so many minutes; 0 = never.
    val remindMinutes: Int = 0,
    val remindTimes: Int = DEFAULT_REMIND_TIMES,
    // Nothing is forwarded before this moment (epoch milliseconds); 0 = not paused.
    val pausedUntil: Long = 0,
    // Where the main hands point while the phone rings; 0 leaves a hand out.
    val callHourHand: Int = 0,
    val callMinuteHand: Int = 0,
    // Rules for calls: the caller's name or number moves the minute hand.
    val callRules: Map<String, Int> = emptyMap(),
    // The call rules read as regular expressions; every other one is plain text.
    val callRegexRules: Set<String> = emptySet(),
) {
    init {
        require(pausedUntil >= 0)
        require(callHourHand in CALL_HAND_RANGE && callMinuteHand in CALL_HAND_RANGE)
        require(callRules.all { (rule, minute) -> rule.isNotBlank() && minute in HandTarget.NUMBERS })
        require(remindMinutes == 0 || remindMinutes in REMIND_MINUTES_RANGE)
        require(remindTimes in REMIND_TIMES_RANGE)
        require(apps.all { (name, number) -> name.isNotBlank() && number in NUMBER_RANGE })
        require(callPulses in PULSE_RANGE)
        require(handSeconds in HAND_SECONDS_RANGE)
        require(people.values.all { names -> names.keys.all { it.isNotBlank() } })
    }

    /**
     * Only selected apps with rules have their notification's names (title, chat, account line) and text read, and
     * only while their hands are shown: rules do nothing else.
     */
    fun wantsSender(packageName: String): Boolean =
        packageName in apps && packageName !in handsOff && people[packageName].orEmpty().isNotEmpty()

    /** Text is read only for selected apps with a text filter or rules. */
    fun wantsText(packageName: String): Boolean =
        (packageName in apps && textFilters[packageName]?.empty == false) || wantsSender(packageName)

    /** [packageName] taken off the list, with everything that was set for it. */
    fun withoutApp(packageName: String): NotificationSettings = copy(
        apps = apps - packageName,
        hands = hands - packageName,
        handsOff = handsOff - packageName,
        people = people - packageName,
        ruleScopes = ruleScopes - packageName,
        regexRules = regexRules - packageName,
        textFilters = textFilters - packageName,
        patterns = patterns - packageName,
    )

    /**
     * The hour hand always points to the app's number. The minute hand comes from the rule that fits ([ruleFor]),
     * else from the app's own setting. Null for an app that is not selected or that only pulses.
     */
    fun handsFor(packageName: String, names: List<String>, text: String = ""): HandTarget? =
        handsWith(packageName, ruleFor(packageName, names, text))

    /** [handsFor] for a notification whose rule is known already; [rule] is null when none fits. */
    fun handsWith(packageName: String, rule: String?): HandTarget? {
        val number = apps[packageName] ?: return null
        if (packageName in handsOff) return null
        return HandTarget(number, (rule?.let { people[packageName].orEmpty()[it] } ?: hands[packageName])?.minute)
    }

    /**
     * The first rule of [packageName] that fits, in the order they are listed and stored ([sorted]). A rule is plain
     * text or, where the user said so, a regular expression; both are found case-insensitively anywhere in the
     * value. Rules are tried first on [names] (sender, chat, account line) — a rule that equals a name before the
     * others — and then on [text] (the message without its title), each rule only where its scope allows. Null when
     * no rule fits.
     */
    fun ruleFor(packageName: String, names: List<String>, text: String = ""): String? {
        if (packageName in handsOff) return null
        val expressions = regexRules[packageName].orEmpty()
        val scopes = ruleScopes[packageName].orEmpty()
        val known = names.map { it.trim() }.filter { it.isNotEmpty() }
        val rules = sorted(people[packageName].orEmpty()).keys
        val inNames = rules.filter { (scopes[it] ?: RuleScope.BOTH) != RuleScope.TEXT }
        val inText = rules.filter { (scopes[it] ?: RuleScope.BOTH) != RuleScope.NAME }
        val found = rules.associateWith { ruleMatcher(it, it in expressions) }
        return inNames.firstOrNull { rule -> known.any { it.equals(rule.trim(), ignoreCase = true) } }
            ?: inNames.firstOrNull { rule -> known.any(found.getValue(rule)) }
            ?: inText.firstOrNull { rule -> found.getValue(rule)(text) }
    }

    /** The caller's name is read from the phone app's call notification only while a call rule needs it. */
    val wantsCaller: Boolean get() = callsEnabled && callRules.isNotEmpty()

    /**
     * The call rule that fits one of [caller] (name, number): one equal to it before the others. A call rule is
     * plain text or a regular expression, like an app's rule.
     */
    fun callRuleFor(caller: List<String>): String? {
        val known = caller.map { it.trim() }.filter { it.isNotEmpty() }
        val rules = sortedCallRules(callRules).keys
        return rules.firstOrNull { rule -> known.any { it.equals(rule.trim(), ignoreCase = true) } }
            ?: rules.firstOrNull { rule -> known.any(ruleMatcher(rule, rule in callRegexRules)) }
    }

    /** Where the hands point while the phone rings: the minute hand from the first call rule that fits. */
    fun callHands(caller: List<String>): HandTarget? = callHandsWith(callRuleFor(caller))

    /** [callHands] for a call whose rule is known already; [rule] is null when none fits. */
    fun callHandsWith(rule: String?): HandTarget? {
        val minute = rule?.let(callRules::get) ?: callMinuteHand
        return HandTarget.of(callHourHand.takeIf { it != 0 }, minute.takeIf { it != 0 })
    }

    fun paused(nowMillis: Long): Boolean = nowMillis < pausedUntil

    /** The lowest number no selected app uses yet, for a newly added app. */
    fun freeNumber(): Int = NUMBER_RANGE.firstOrNull { it !in apps.values } ?: NUMBER_RANGE.first

    /** [nowMillis] is the wall clock for a pause; left out, a pause is not looked at. */
    fun permits(minute: Int, isoDayOfWeek: Int, phoneDnd: Boolean, nowMillis: Long = Long.MAX_VALUE): Boolean =
        enabled && !paused(nowMillis) && !(followPhoneDnd && phoneDnd) && !quietHours.contains(minute, isoDayOfWeek)

    fun permitsCalls(minute: Int, isoDayOfWeek: Int, phoneDnd: Boolean, nowMillis: Long = Long.MAX_VALUE): Boolean =
        callsEnabled && !paused(nowMillis) && !(followPhoneDnd && phoneDnd) &&
            !quietHours.contains(minute, isoDayOfWeek)

    companion object {
        // One vibrator_start pattern; no artificial cap below what the watch accepts.
        val PULSE_RANGE = 1..WatchProtocol.MAX_VIBRATION_PULSES

        // An app's number is a number on the dial; more pulses than one pattern holds go out as two.
        val NUMBER_RANGE = HandTarget.NUMBERS

        // Steps of a compiled expression; usual rules have 10–50, nested counts like (.{0,1000}){30} many thousands.
        private const val MAX_EXPRESSION_STEPS = 1000

        /**
         * The rule as a case-insensitive regular expression; null when it is not a valid one. RE2 syntax, without
         * lookahead, lookbehind and backreferences: matching takes time in proportion to the text and to the size of
         * the expression. With that size limited, a rule cannot hold up the app.
         */
        internal fun ruleRegex(rule: String): Pattern? = runCatching {
            Pattern.compile(rule.trim(), Pattern.CASE_INSENSITIVE)
        }.getOrNull()?.takeIf { it.programSize() <= MAX_EXPRESSION_STEPS }

        /** Whether [rule] can be used as a regular expression. */
        fun validExpression(rule: String): Boolean = ruleRegex(rule) != null

        /**
         * Tells whether [rule] is found in a value, case-insensitively: as plain text, or as a regular expression
         * when [regex]. An expression that is not valid, or that the engine fails on, is never found.
         */
        fun ruleMatcher(rule: String, regex: Boolean): (String) -> Boolean {
            val words = rule.trim()
            if (!regex) return { it.contains(words, ignoreCase = true) }
            val expression = ruleRegex(words) ?: return { false }
            return { value -> runCatching { expression.matcher(value).find() }.getOrDefault(false) }
        }

        /** Rules in the order of the minute hand (unset = 12), then by name. */
        fun sorted(rules: Map<String, HandTarget>): Map<String, HandTarget> =
            rules.entries.sortedWith(compareBy({ it.value.minute ?: 12 }, { it.key.lowercase() }))
                .associate { it.key to it.value }

        /** The lowest minute number no rule of the app uses yet. */
        fun freeMinute(rules: Map<String, HandTarget>, own: HandTarget?): Int {
            val used = rules.values.map { it.minute ?: 12 } + (own?.minute ?: 12)
            return HandTarget.NUMBERS.firstOrNull { it !in used } ?: 12
        }

        /** Call rules in the order of the minute hand, then by name. */
        fun sortedCallRules(rules: Map<String, Int>): Map<String, Int> =
            rules.entries.sortedWith(compareBy({ it.value }, { it.key.lowercase() })).associate { it.key to it.value }

        /** The lowest minute number no call rule uses yet. */
        fun freeCallMinute(rules: Map<String, Int>, own: Int): Int =
            HandTarget.NUMBERS.firstOrNull { it !in rules.values && it != own } ?: 12

        // A hand of the call's position: a dial number, or 0 to leave the hand out.
        val CALL_HAND_RANGE = 0..12
        val HAND_SECONDS_RANGE = 3..60
        const val DEFAULT_HAND_SECONDS = 8
        val REMIND_MINUTES_RANGE = 1..30
        val REMIND_TIMES_RANGE = 1..10
        const val DEFAULT_REMIND_MINUTES = 5
        const val DEFAULT_REMIND_TIMES = 3
    }
}

/** Metadata only. Notification text, titles, contacts and extras never cross this boundary. */
data class NotificationEvent(
    val packageName: String,
    val key: String,
    val postedAt: Long,
    val ongoing: Boolean = false,
    val groupSummary: Boolean = false,
    val silent: Boolean = false,
    val onlyAlertOnce: Boolean = false,
    val localOnly: Boolean = false,
    val suspended: Boolean = false,
    // Sender, chat and account names, read only for apps with rules; kept in memory, never logged.
    val senders: List<String> = emptyList(),
    // Title and message text, read only for apps with a text filter or rules; kept in memory, never logged.
    val text: String = "",
    // The message text without its title, for rules that look in the text only; kept in memory, never logged.
    val body: String = "",
) {
    override fun toString(): String = "NotificationEvent(redacted)"
}

/** Why a notification from a selected app was not forwarded; never carries anything about the notification. */
enum class NotificationSkip {
    FORWARDING_OFF,
    PAUSED,
    PHONE_DND,
    QUIET_HOURS,
    PHONE_IN_USE,
    SILENT,
    TEXT_FILTER,
    NOT_READY,
    TOO_SOON,
}

/** Main-thread policy: no queue, no replay, bounded duplicate history and a monotonic flood limit. */
class NotificationPolicy(private val ownPackage: String) {
    private val recent = linkedMapOf<String, Long>()
    private var lastAccepted: Long? = null

    /**
     * Set by [select] when it turns down a new notification from a selected app. Null after an accepted one and
     * for everything that is never forwarded (updates, ongoing ones, group summaries, other apps).
     */
    var skipped: NotificationSkip? = null
        private set

    fun remember(event: NotificationEvent) {
        val latest = maxOf(recent[event.key] ?: Long.MIN_VALUE, event.postedAt)
        recent.remove(event.key)
        recent[event.key] = latest
        if (recent.size > HISTORY_LIMIT) recent.remove(recent.keys.first())
    }

    fun removed(key: String) {
        recent.remove(key)
    }

    fun reset() {
        recent.clear()
        lastAccepted = null
        skipped = null
    }

    fun select(
        event: NotificationEvent,
        settings: NotificationSettings,
        elapsedMillis: Long,
        minute: Int,
        isoDayOfWeek: Int,
        phoneDnd: Boolean,
        ready: Boolean,
        phoneInUse: Boolean = false,
        paused: Boolean = false,
    ): Int? {
        skipped = null
        val previous = recent[event.key]
        remember(event)
        if (previous != null && (event.postedAt <= previous || event.onlyAlertOnce)) return null
        if (event.packageName == ownPackage || event.ongoing || event.groupSummary || event.localOnly ||
            event.suspended
        ) {
            return null
        }
        val pulses = settings.apps[event.packageName] ?: return null
        if (!settings.enabled) return skip(NotificationSkip.FORWARDING_OFF)
        if (paused) return skip(NotificationSkip.PAUSED)
        if (settings.followPhoneDnd && phoneDnd) return skip(NotificationSkip.PHONE_DND)
        if (settings.quietHours.contains(minute, isoDayOfWeek)) return skip(NotificationSkip.QUIET_HOURS)
        if (settings.skipWhilePhoneInUse && phoneInUse) return skip(NotificationSkip.PHONE_IN_USE)
        if (event.silent && !settings.includeSilent) return skip(NotificationSkip.SILENT)
        val filter = settings.textFilters[event.packageName]
        if (filter != null && !filter.empty && !filter.allows(event.text)) return skip(NotificationSkip.TEXT_FILTER)
        if (!ready) return skip(NotificationSkip.NOT_READY)
        val last = lastAccepted
        if (last != null && elapsedMillis - last < MIN_INTERVAL_MILLIS) return skip(NotificationSkip.TOO_SOON)
        // Reserve before attempting a write: an uncertain BLE outcome must never cause a retry.
        lastAccepted = elapsedMillis
        return pulses
    }

    private fun skip(reason: NotificationSkip): Int? {
        skipped = reason
        return null
    }

    companion object {
        const val MIN_INTERVAL_MILLIS = 5000L
        private const val HISTORY_LIMIT = 128
    }
}
