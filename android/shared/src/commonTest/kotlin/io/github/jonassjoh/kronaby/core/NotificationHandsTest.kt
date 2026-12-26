package io.github.jonassjoh.kronaby.core

import io.github.jonassjoh.kronaby.core.dial.HandAngles
import io.github.jonassjoh.kronaby.core.notifications.HandTarget
import io.github.jonassjoh.kronaby.core.notifications.NotificationSettings
import io.github.jonassjoh.kronaby.core.notifications.RuleScope
import io.github.jonassjoh.kronaby.core.notifications.TextFilter
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NotificationHandsTest {
    private val signal = "org.thoughtcrime.securesms"
    private val settings = NotificationSettings(
        apps = mapOf(signal to 1, "mail" to 2),
        hands = mapOf(signal to HandTarget(hour = 3)),
        people = mapOf(signal to mapOf("Anna" to HandTarget(6, 9), "Anna Schmidt" to HandTarget(12, 1))),
    )

    @Test
    fun handNumbersBecomeAnglesAndUnsetHandsPointToTwelve() {
        assertEquals(HandAngles(90, 0), HandTarget(hour = 3).angles())
        assertEquals(HandAngles(0, 270), HandTarget(12, 9).angles())
        assertNull(HandTarget.of(null, null))
        assertFailsWith<IllegalArgumentException> { HandTarget(13, null) }
        assertFailsWith<IllegalArgumentException> { HandTarget(null, null) }
    }

    @Test
    fun theHourIsTheAppsNumberAndRulesSetOnlyTheMinute() {
        // A rule's own hour is ignored: the hour hand always shows the app's number.
        assertEquals(HandTarget(1, 1), settings.handsFor(signal, listOf("anna schmidt")))
        assertEquals(HandTarget(1, 9), settings.handsFor(signal, listOf("Anna Müller")))
        assertEquals(HandTarget(hour = 1), settings.handsFor(signal, listOf("Bob")))
        assertEquals(HandTarget(hour = 1), settings.handsFor(signal, emptyList()))
        // A selected app without anything set still shows its number.
        assertEquals(HandTarget(hour = 2), settings.handsFor("mail", listOf("Anna")))
        assertNull(settings.handsFor("other", listOf("Anna")))
        assertTrue(settings.wantsSender(signal))
        assertTrue(settings.wantsText(signal))
        assertFalse(settings.wantsSender("mail"))
        assertFalse(settings.wantsText("mail"))
    }

    @Test
    fun anAppThatOnlyPulsesShowsNoHandsAndHasNothingRead() {
        val pulsing = settings.copy(handsOff = setOf(signal))
        assertNull(pulsing.handsFor(signal, listOf("Anna Schmidt")))
        assertFalse(pulsing.wantsSender(signal))
        assertFalse(pulsing.wantsText(signal))
        assertEquals(HandTarget(hour = 2), pulsing.handsFor("mail", emptyList()))
    }

    @Test
    fun anAppTakenOffTheListHasNothingReadAndKeepsNothing() {
        val filtered = settings.copy(
            textFilters = mapOf(signal to TextFilter(include = listOf("urgent")), "gone" to TextFilter(listOf("x"))),
            people = settings.people + ("gone" to mapOf("Anna" to HandTarget(1, 1))),
            patterns = mapOf(signal to "long"),
            ruleScopes = mapOf(signal to mapOf("Anna" to RuleScope.NAME)),
            regexRules = mapOf(signal to setOf("Anna")),
            handsOff = setOf("mail"),
        )
        // Settings left over for an app that is not selected do not make its notifications be read.
        assertFalse(filtered.wantsSender("gone"))
        assertFalse(filtered.wantsText("gone"))
        assertTrue(filtered.wantsText(signal))

        val removed = filtered.withoutApp(signal)
        assertEquals(mapOf("mail" to 2), removed.apps)
        assertFalse(removed.wantsSender(signal))
        assertFalse(removed.wantsText(signal))
        assertEquals(setOf("gone"), removed.textFilters.keys + removed.people.keys)
        assertTrue(removed.hands.isEmpty() && removed.patterns.isEmpty())
        assertTrue(removed.ruleScopes.isEmpty() && removed.regexRules.isEmpty())
        // Another app's settings stay.
        assertEquals(setOf("mail"), removed.handsOff)
        assertTrue(filtered.withoutApp("mail").handsOff.isEmpty())
    }

    @Test
    fun rulesMatchNamesBeforeWordsInTheText() {
        val rules = NotificationSettings(
            apps = mapOf("beer" to 11, "mail" to 1),
            hands = mapOf("beer" to HandTarget(11, 11), "mail" to HandTarget(1, 3)),
            people = mapOf(
                "beer" to mapOf("Cheers" to HandTarget(11, 1), "Anna" to HandTarget(11, 2)),
                "mail" to mapOf("work@example.org" to HandTarget(1, 1)),
            ),
        )
        assertEquals(HandTarget(11, 1), rules.handsFor("beer", listOf("Bob"), "Bob says CHEERS!"))
        // The sender's name wins over a word in the text.
        assertEquals(HandTarget(11, 2), rules.handsFor("beer", listOf("Anna"), "Anna says cheers"))
        assertEquals(HandTarget(11, 11), rules.handsFor("beer", listOf("Bob"), "Bob is having a drink"))
        // A mail account arrives as one of the names (the notification's account line).
        assertEquals(HandTarget(1, 1), rules.handsFor("mail", listOf("Someone", "work@example.org · Inbox")))
        assertEquals(HandTarget(1, 3), rules.handsFor("mail", listOf("Someone", "home@example.org")))
    }

    @Test
    fun rulesAreTriedInTheOrderTheyAreListedNotTheOrderTheyWereAdded() {
        // "Team" was added first and got a higher minute hand later; a restart reads the rules back by minute hand.
        val added = NotificationSettings(
            apps = mapOf("chat" to 2),
            people = mapOf("chat" to mapOf("Team" to HandTarget(2, 5), "Anna" to HandTarget(2, 2))),
        )
        val reloaded = added.copy(people = mapOf("chat" to NotificationSettings.sorted(added.people.getValue("chat"))))
        for (rules in listOf(added, reloaded)) {
            assertEquals("Anna", rules.ruleFor("chat", listOf("Anna, Team")))
            assertEquals("Anna", rules.ruleFor("chat", emptyList(), "Team: Anna is late"))
            assertEquals(HandTarget(2, 2), rules.handsFor("chat", listOf("Anna, Team")))
        }
    }

    @Test
    fun rulesAreListedByMinuteHandAndNewOnesTakeAFreeNumber() {
        val rules = mapOf(
            "c" to HandTarget(2, 4),
            "b" to HandTarget(2, null),
            "a" to HandTarget(2, 4),
            "d" to HandTarget(2, 1),
        )
        assertEquals(listOf("d", "a", "c", "b"), NotificationSettings.sorted(rules).keys.toList())
        assertEquals(2, NotificationSettings.freeMinute(rules, null))
        assertEquals(3, NotificationSettings.freeMinute(rules, HandTarget(2, 2)))
        assertEquals(3, NotificationSettings(apps = mapOf("a" to 1, "b" to 2, "c" to 4)).freeNumber())
        assertFailsWith<IllegalArgumentException> { NotificationSettings(apps = mapOf("a" to 13)) }
    }

    @Test
    fun anExpressionThatWouldBacktrackWithoutEndStillAnswers() {
        val slow = "a*a*a*a*a*a*a*a*!"
        val rules = NotificationSettings(
            apps = mapOf("chat" to 4),
            people = mapOf("chat" to mapOf(slow to HandTarget(4, 1), "Bob" to HandTarget(4, 2))),
            regexRules = mapOf("chat" to setOf(slow)),
        )
        var found: String? = null
        // On a thread of its own: an engine that backtracks would otherwise hang the tests instead of failing one.
        val search =
            thread(isDaemon = true) { found = rules.ruleFor("chat", listOf("Carl"), "a".repeat(4000) + " Bob") }
        search.join(20_000)
        assertFalse(search.isAlive, "still searching")
        assertEquals("Bob", found)
    }

    @Test
    fun anExpressionWithHugeNestedCountsIsNotValid() {
        assertFalse(NotificationSettings.validExpression("(.{0,1000}){30}!"))
        assertFalse(NotificationSettings.validExpression("(.{0,100}){100}!"))
        assertTrue(NotificationSettings.validExpression("(ticket|order) #\\d{4,8}.{0,200}(urgent|asap)"))
    }

    @Test
    fun lookaroundAndBackreferencesAreNotValid() {
        assertNull(NotificationSettings.ruleRegex("Anna(?!s)"))
        assertNull(NotificationSettings.ruleRegex("(?<=from )Anna"))
        assertNull(NotificationSettings.ruleRegex("(\\w)\\1"))
        val any = NotificationSettings.ruleRegex("ÅSA|ö+")
        assertTrue(any != null && any.matcher("hej åsa").find() && any.matcher("Ö").find())
    }
}

class TextFilterTest {
    @Test
    fun includeAndExcludeAreCaseInsensitive() {
        val filter = io.github.jonassjoh.kronaby.core.notifications.TextFilter(
            listOf("Paket", "DHL"),
            listOf("Werbung"),
        )
        assertTrue(filter.allows("Ihr dhl Paket kommt"))
        assertFalse(filter.allows("Werbung: DHL Rabatt"))
        assertFalse(filter.allows("Hallo"))
        assertTrue(io.github.jonassjoh.kronaby.core.notifications.TextFilter(exclude = listOf("spam")).allows("Hallo"))
        assertEquals(
            listOf("a", "b c"),
            io.github.jonassjoh.kronaby.core.notifications.TextFilter.words(" a, b c ,,a"),
        )
    }
}

class VibrationPatternTest {
    @Test
    fun presetsAndCustomPatternsAreValidated() {
        val v = io.github.jonassjoh.kronaby.core.protocol.VibrationPattern
        assertEquals(listOf(800), v.parse("long"))
        assertEquals(listOf(200, 100, 600), v.parse("200,100,600"))
        assertNull(v.parse("200,100"))
        assertNull(v.parse("5000"))
        assertNull(v.parse("abc"))
        assertTrue(v.PRESETS.values.all(v::valid))
    }

    @Test
    fun rulesAreRegularExpressionsOnlyWhereSwitchedOnAndLimitedToTheirScope() {
        val rules = NotificationSettings(
            apps = mapOf("chat" to 4),
            people = mapOf(
                "chat" to mapOf(
                    "^Anna( S.*)?$" to HandTarget(4, 1),
                    "urgent|asap" to HandTarget(4, 2),
                    "Bob" to HandTarget(4, 3),
                    "[broken" to HandTarget(4, 5),
                    "[JIRA]" to HandTarget(4, 6),
                ),
            ),
            ruleScopes = mapOf("chat" to mapOf("urgent|asap" to RuleScope.TEXT, "Bob" to RuleScope.NAME)),
            regexRules = mapOf("chat" to setOf("^Anna( S.*)?$", "urgent|asap", "[broken")),
        )
        assertEquals(HandTarget(4, 1), rules.handsFor("chat", listOf("anna schmidt"), "hi"))
        assertEquals(HandTarget(hour = 4), rules.handsFor("chat", listOf("Annabel"), "hi"))
        assertEquals(HandTarget(4, 2), rules.handsFor("chat", listOf("Carl"), "This is URGENT"))
        // A text-only rule ignores the names, a name-only rule the text.
        assertEquals(HandTarget(hour = 4), rules.handsFor("chat", listOf("Urgent news"), "hi"))
        assertEquals(HandTarget(hour = 4), rules.handsFor("chat", listOf("Carl"), "Bob said so"))
        assertEquals(HandTarget(4, 3), rules.handsFor("chat", listOf("Bobby"), "hi"))
        // An expression that is not valid never fits.
        assertEquals(HandTarget(hour = 4), rules.handsFor("chat", listOf("a [broken one"), "[broken too"))
        assertNull(NotificationSettings.ruleRegex("(open"))
        // Plain text is taken as written: brackets are no character class.
        assertEquals(HandTarget(4, 6), rules.handsFor("chat", listOf("Carl"), "[jira] ticket moved"))
        assertEquals(HandTarget(hour = 4), rules.handsFor("chat", listOf("Carl"), "just an I"))
    }

    @Test
    fun aRegularExpressionIsTriedBeforeALaterPlainTextRule() {
        val rules = NotificationSettings(
            apps = mapOf("chat" to 4),
            people = mapOf("chat" to mapOf("An+a" to HandTarget(4, 1), "Bob" to HandTarget(4, 3))),
            regexRules = mapOf("chat" to setOf("An+a")),
        )
        assertEquals("An+a", rules.ruleFor("chat", listOf("Annna"), "from Bob"))
        assertEquals("Bob", rules.ruleFor("chat", listOf("Carl"), "from Bob"))
        assertNull(rules.ruleFor("chat", listOf("Carl"), "hi"))
        assertEquals(HandTarget(4, 3), rules.handsWith("chat", "Bob"))
        assertEquals(HandTarget(hour = 4), rules.handsWith("chat", null))
    }
}
