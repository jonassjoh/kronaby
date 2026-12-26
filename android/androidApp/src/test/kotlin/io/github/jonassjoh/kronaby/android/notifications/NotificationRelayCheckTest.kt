package io.github.jonassjoh.kronaby.android.notifications

import io.github.jonassjoh.kronaby.android.persistence.TestPreferences
import io.github.jonassjoh.kronaby.android.ui.notifications.minutesUntilMorning
import io.github.jonassjoh.kronaby.android.ui.notifications.withAppFrom
import io.github.jonassjoh.kronaby.core.connection.WatchCommandClient
import io.github.jonassjoh.kronaby.core.dial.HandAngles
import io.github.jonassjoh.kronaby.core.notifications.HandTarget
import io.github.jonassjoh.kronaby.core.notifications.NotificationEvent
import io.github.jonassjoh.kronaby.core.notifications.NotificationSettings
import io.github.jonassjoh.kronaby.core.notifications.RuleScope
import io.github.jonassjoh.kronaby.core.notifications.TextFilter
import io.github.jonassjoh.kronaby.core.protocol.WatchCommand
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Pause, the outcome kept per app and the test send. */
@OptIn(ExperimentalCoroutinesApi::class)
class NotificationRelayCheckTest {
    private val selected = NotificationSettings(
        enabled = true,
        apps = mapOf("chat" to 2),
        hands = mapOf("chat" to HandTarget(2, 7)),
        people = mapOf("chat" to mapOf("anna" to HandTarget(2, 3))),
    )

    private class Watch : WatchCommandClient {
        var writes = 0
        var commands = true
        var fails = false
        override fun hasCommand(command: WatchCommand) = commands && command != WatchCommand.REMOTE_DATA_CONFIG
        override suspend fun send(command: WatchCommand, encode: (Int) -> ByteArray) {
            if (fails) error("BLE failure")
            writes++
        }
    }

    private class Fixture(scope: TestScope) {
        val watch = Watch()
        var target: Watch? = watch
        var ready = true
        var linked = true
        var dnd = false
        var elapsed = 0L
        var clock = 1_000_000L
        val log = mutableListOf<String>()
        val shown = mutableListOf<HandAngles>()
        var restored = 0
        val refusals = mutableListOf<NotificationResult>()
        val relay = NotificationRelay(
            NotificationSettingsStore(TestPreferences().instance, TestPreferences().instance),
            "self", scope, { target }, { ready }, { true }, { elapsed },
            { LocalDateTime.of(2026, 12, 20, 12, 0) },
            { dnd }, {},
            showHands = {
                shown += it
                true
            },
            restoreHands = { restored++ },
            log = { log += it },
            epochMillis = { clock },
            watchReady = { linked },
        )

        fun test(minute: Int? = null) = relay.test("chat", minute) { refusals += it }

        fun post(key: String, sender: String = "") {
            elapsed += 10_000
            relay.posted(NotificationEvent("chat", key, 1, senders = listOfNotNull(sender.takeIf { it.isNotEmpty() })))
        }
    }

    @Test
    fun theLastOutcomeOfAnAppIsKeptWithItsRule() = runTest {
        val f = Fixture(this)
        f.relay.configure(selected)
        f.relay.listenerConnected(emptyList())
        assertTrue(f.relay.outcomes.value.isEmpty())

        f.post("one", "Anna Schmidt")
        advanceUntilIdle()
        assertEquals(
            NotificationOutcome(NotificationResult.FORWARDED, 1_000_000, "anna"),
            f.relay.outcomes.value["chat"],
        )

        f.clock = 2_000_000
        f.dnd = true
        f.post("two")
        assertEquals(NotificationOutcome(NotificationResult.PHONE_DND, 2_000_000), f.relay.outcomes.value["chat"])

        f.dnd = false
        f.target = null
        f.post("three")
        assertEquals(NotificationResult.NOT_CONNECTED, f.relay.outcomes.value["chat"]?.result)

        // Switched off is shown on the page but is nothing for the log.
        f.target = f.watch
        val lines = f.log.size
        f.relay.configure(selected.copy(enabled = false))
        f.post("four")
        assertEquals(NotificationResult.FORWARDING_OFF, f.relay.outcomes.value["chat"]?.result)
        assertEquals(lines, f.log.size)

        // An app that is no longer selected is forgotten with the next outcome.
        f.relay.configure(selected.copy(apps = mapOf("mail" to 1), hands = emptyMap(), people = emptyMap()))
        f.elapsed += 10_000
        f.relay.posted(NotificationEvent("mail", "five", 1))
        advanceUntilIdle()
        assertEquals(setOf("mail"), f.relay.outcomes.value.keys)
    }

    @Test
    fun aWatchOutOfRangeIsNotConnectedAndNotUnableToVibrate() = runTest {
        val f = Fixture(this)
        f.relay.configure(selected)
        f.relay.listenerConnected(emptyList())
        // A lost link leaves its session behind, with the commands gone.
        f.watch.commands = false
        f.linked = false
        f.post("away")
        assertEquals(NotificationResult.NOT_CONNECTED, f.relay.outcomes.value["chat"]?.result)
        assertTrue(f.log.last().endsWith("watch not connected"))

        f.linked = true
        f.post("no command")
        assertEquals(NotificationResult.NO_VIBRATION, f.relay.outcomes.value["chat"]?.result)
    }

    @Test
    fun forwardedIsSaidOnlyOnceTheWatchHasTakenThePulses() = runTest {
        val f = Fixture(this)
        f.relay.configure(selected.copy(remindMinutes = 1, remindTimes = 1))
        f.relay.listenerConnected(emptyList())
        f.watch.fails = true
        f.post("lost")
        advanceUntilIdle()
        assertEquals(NotificationResult.NOT_CONNECTED, f.relay.outcomes.value["chat"]?.result)
        assertTrue(f.log.last().endsWith("the write to the watch failed"))

        // Free when it came, busy again by the time it is written: nothing is sent, and no hands either.
        f.watch.fails = false
        f.post("late")
        f.ready = false
        advanceUntilIdle()
        assertEquals(NotificationResult.CONNECTION_CHANGED, f.relay.outcomes.value["chat"]?.result)
        assertEquals(0, f.watch.writes)
        assertTrue(f.shown.isEmpty())
        assertTrue(f.log.none { "forwarded to the watch" in it })

        f.ready = true
        f.post("sent")
        runCurrent()
        assertEquals(NotificationResult.FORWARDED, f.relay.outcomes.value["chat"]?.result)
        assertEquals("Notification forwarded to the watch", f.log.last())
        // Only what was forwarded is reminded of.
        advanceUntilIdle()
        assertEquals(2, f.watch.writes)
    }

    @Test
    fun aWatchSlotAddedWhileTheListenerIsConnectedIsSeededAndToldFromThenOn() = runTest {
        val first = Fixture(this)
        val added = Fixture(this)
        first.relay.configure(selected)
        first.relay.listenerConnected(emptyList())
        val old = NotificationEvent("chat", "old", 1)
        // Not connected: nothing to follow, nobody is asked for the cards.
        assertTrue(followSlots(emptyList(), listOf(first.relay)) { error("not asked") }.isEmpty())

        val both = followSlots(listOf(first.relay), listOf(first.relay, added.relay)) { listOf(old) }
        assertEquals(listOf(first.relay, added.relay), both)
        assertTrue(added.relay.connected.value)
        // The card that was already there is not forwarded to the new watch, the next one is.
        added.relay.posted(old)
        advanceUntilIdle()
        assertEquals(0, added.watch.writes)
        added.post("new")
        advanceUntilIdle()
        assertEquals(1, added.watch.writes)

        // A removed slot is let go.
        assertEquals(listOf(added.relay), followSlots(both, listOf(added.relay)) { error("not asked") })
        assertFalse(first.relay.connected.value)
        assertTrue(added.relay.connected.value)
    }

    @Test
    fun aPauseHoldsNotificationsBackUntilItEndsOrIsEnded() = runTest {
        val f = Fixture(this)
        f.relay.configure(selected)
        f.relay.listenerConnected(emptyList())
        f.relay.pause(30)
        assertTrue(f.relay.paused)
        assertEquals(1_000_000 + 30 * 60_000L, f.relay.settings.value.pausedUntil)

        f.post("held")
        advanceUntilIdle()
        assertEquals(0, f.watch.writes)
        assertEquals(NotificationResult.PAUSED, f.relay.outcomes.value["chat"]?.result)
        assertTrue(f.log.last().endsWith("forwarding is paused"))

        f.clock += 30 * 60_000L
        assertFalse(f.relay.paused)
        f.post("after")
        advanceUntilIdle()
        assertEquals(1, f.watch.writes)

        f.relay.pause(60)
        f.relay.resume()
        assertFalse(f.relay.paused)
        assertEquals(0, f.relay.settings.value.pausedUntil)
        f.post("resumed")
        advanceUntilIdle()
        assertEquals(2, f.watch.writes)
    }

    @Test
    fun theTestSendIgnoresDoNotDisturbAndAPause() = runTest {
        val f = Fixture(this)
        f.relay.configure(selected.copy(enabled = false))
        f.dnd = true
        f.relay.pause(30)

        f.test()
        advanceUntilIdle()
        assertEquals(1, f.watch.writes)
        assertEquals(HandTarget(2, 7).angles(), f.shown.last())
        assertNull(f.relay.outcomes.value["chat"])
        assertEquals("Test sent to the watch", f.log.last())

        // A rule's minute hand instead of the app's own.
        f.test(minute = 3)
        advanceUntilIdle()
        assertEquals(HandTarget(2, 3).angles(), f.shown.last())

        // An app that is not on the list has nothing to test.
        f.relay.test("other") { f.refusals += it }
        advanceUntilIdle()
        assertEquals(2, f.watch.writes)
        assertTrue(f.refusals.isEmpty())
    }

    @Test
    fun aTestThatCannotGoOutSaysWhyAndWritesOneLogLine() = runTest {
        val f = Fixture(this)
        f.relay.configure(selected)

        // Away: said at once, not after a wait.
        f.linked = false
        f.test()
        runCurrent()
        assertEquals(listOf(NotificationResult.NOT_CONNECTED), f.refusals)
        assertEquals(listOf("Test not sent to the watch: watch not connected"), f.log)
        f.linked = true
        f.target = null
        f.test()
        runCurrent()
        assertEquals(List(2) { NotificationResult.NOT_CONNECTED }, f.refusals)

        f.target = f.watch
        f.watch.commands = false
        f.test()
        runCurrent()
        assertEquals(NotificationResult.NO_VIBRATION, f.refusals.last())

        // Busy: waited for, and said when the wait ran out.
        f.watch.commands = true
        f.ready = false
        f.log.clear()
        f.test()
        advanceTimeBy(9_000)
        assertEquals(3, f.refusals.size)
        advanceUntilIdle()
        assertEquals(NotificationResult.WATCH_BUSY, f.refusals.last())
        assertEquals(listOf("Test not sent to the watch: watch stayed busy for 10 s"), f.log)

        // A write that fails is no silent test either.
        f.ready = true
        f.watch.fails = true
        f.log.clear()
        f.test()
        advanceUntilIdle()
        assertEquals(NotificationResult.NOT_CONNECTED, f.refusals.last())
        assertEquals(listOf("Test not sent to the watch: the write to the watch failed"), f.log)
        assertEquals(0, f.watch.writes)
        assertTrue(f.shown.isEmpty())
    }

    @Test
    fun aTestWaitsForABusyWatchLikeANotification() = runTest {
        val f = Fixture(this)
        f.relay.configure(selected)
        f.ready = false
        f.test()
        // Another tap replaces the test that waits.
        advanceTimeBy(1_000)
        f.test(minute = 3)
        advanceTimeBy(3_000)
        assertEquals(0, f.watch.writes)
        f.ready = true
        advanceUntilIdle()
        assertEquals(1, f.watch.writes)
        assertEquals(listOf(HandTarget(2, 3).angles()), f.shown)
        assertTrue(f.refusals.isEmpty())
    }

    @Test
    fun aTestDuringTheHandsOfAnEarlierOneTakesOverTheDisplay() = runTest {
        val f = Fixture(this)
        f.relay.configure(selected.copy(handSeconds = 20))
        f.test()
        advanceTimeBy(5_000)
        assertEquals(1, f.shown.size)

        f.test(minute = 3)
        advanceTimeBy(5_000)
        assertEquals(2, f.watch.writes)
        assertEquals(HandTarget(2, 3).angles(), f.shown.last())
        // The dial goes back once, after the hands of the second tap.
        advanceTimeBy(13_000)
        assertEquals(0, f.restored)
        advanceUntilIdle()
        assertEquals(1, f.restored)
        assertTrue(f.refusals.isEmpty())
    }

    @Test
    fun pauseAndCallSettingsSurviveStorage() {
        val apps = TestPreferences()
        val options = TestPreferences()
        val saved = selected.copy(
            pausedUntil = 123_456,
            callsEnabled = true,
            callHourHand = 12,
            callMinuteHand = 6,
            callRules = mapOf("schmidt" to 4, """^\+49""" to 2),
            callRegexRules = setOf("""^\+49"""),
        )
        NotificationSettingsStore(apps.instance, options.instance).save(saved)
        val loaded = NotificationSettingsStore(apps.instance, options.instance).load()
        assertEquals(123_456, loaded.pausedUntil)
        assertEquals(12, loaded.callHourHand)
        assertEquals(6, loaded.callMinuteHand)
        assertEquals(saved.callRules, loaded.callRules)
        assertEquals(listOf("""^\+49""", "schmidt"), loaded.callRules.keys.toList())
        assertEquals(saved.callRegexRules, loaded.callRegexRules)
        // A call rule that is not listed as plain text is a regular expression.
        options.values.remove("calls.rules.text.v1")
        val unlisted = NotificationSettingsStore(apps.instance, options.instance).load()
        assertEquals(saved.callRules.keys, unlisted.callRegexRules)
    }

    @Test
    fun removingAnAppDropsWhatWasSetForItAndUndoBringsItBack() {
        val full = selected.copy(
            apps = mapOf("chat" to 2, "mail" to 1),
            handsOff = setOf("chat"),
            ruleScopes = mapOf("chat" to mapOf("anna" to RuleScope.NAME)),
            regexRules = mapOf("chat" to setOf("anna")),
            textFilters = mapOf("chat" to TextFilter(listOf("new"), listOf("ad")), "mail" to TextFilter(listOf("x"))),
            patterns = mapOf("chat" to "long"),
        )
        val removed = full.withoutApp("chat")
        val store = NotificationSettingsStore(TestPreferences().instance, TestPreferences().instance)
        store.save(removed)
        // Nothing of it is kept, so adding it again later does not bring an old filter or pattern back.
        assertEquals(removed, store.load())
        assertEquals(setOf("mail"), store.load().textFilters.keys)
        assertTrue(store.load().patterns.isEmpty())
        // Undo has everything from before the removal.
        assertEquals(full, removed.withAppFrom(full, "chat"))
    }

    @Test
    fun untilMorningMeansTheNextSixOClock() {
        fun at(month: Int, day: Int, hour: Int) =
            ZonedDateTime.of(2026, month, day, hour, 0, 0, 0, ZoneId.of("Europe/Berlin"))
        assertEquals(60, minutesUntilMorning(at(12, 20, 5)))
        assertEquals(24 * 60, minutesUntilMorning(at(12, 20, 6)))
        assertEquals(7 * 60, minutesUntilMorning(at(12, 20, 23)))
        // The nights in which the clocks change are an hour shorter and an hour longer.
        assertEquals(6 * 60, minutesUntilMorning(at(3, 28, 23)))
        assertEquals(8 * 60, minutesUntilMorning(at(10, 24, 23)))
    }
}
