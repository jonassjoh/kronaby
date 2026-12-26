package io.github.jonassjoh.kronaby.android.notifications

import io.github.jonassjoh.kronaby.android.persistence.TestPreferences
import io.github.jonassjoh.kronaby.core.connection.WatchCommandClient
import io.github.jonassjoh.kronaby.core.dial.HandAngles
import io.github.jonassjoh.kronaby.core.notifications.HandTarget
import io.github.jonassjoh.kronaby.core.notifications.NotificationEvent
import io.github.jonassjoh.kronaby.core.notifications.NotificationSettings
import io.github.jonassjoh.kronaby.core.notifications.QuietHours
import io.github.jonassjoh.kronaby.core.protocol.MessagePack
import io.github.jonassjoh.kronaby.core.protocol.WatchCommand
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class NotificationRelayTest {
    private val selected = NotificationSettings(enabled = true, apps = mapOf("chat" to 2))
    private fun event(key: String = "one", time: Long = 1) = NotificationEvent("chat", key, time)

    private class Watch : WatchCommandClient {
        val packets = mutableListOf<ByteArray>()
        var supported = true
        var fail = false
        var gate: CompletableDeferred<Unit>? = null
        override fun hasCommand(command: WatchCommand) = supported
        override suspend fun send(command: WatchCommand, encode: (Int) -> ByteArray) {
            gate?.await()
            if (fail) error("BLE failure")
            packets += encode(201)
        }
    }

    private class Fixture(scope: TestScope, hands: Boolean = false) {
        val first = Watch()
        var target: Watch? = first
        var ready = true
        var granted = true
        var dnd = false
        var inUse = false
        var pressWaits = false
        var minute = 12 * 60
        var day = 1
        var elapsed = 0L
        var failures = 0
        var ringing = false
        val log = mutableListOf<String>()
        val shown = mutableListOf<HandAngles>()
        var restored = 0
        var showGate: CompletableDeferred<Unit>? = null
        var showFails = false
        var restoreFails = false
        val store = NotificationSettingsStore(TestPreferences().instance, TestPreferences().instance)
        val relay = NotificationRelay(
            store, "self", scope, { target }, { ready }, { granted }, { elapsed },
            { LocalDate.of(2026, 11, 9).plusDays((day - 1).toLong()).atStartOfDay().plusMinutes(minute.toLong()) },
            { dnd }, { failures++ },
            ringingWithPermission = { ringing },
            showHands = { angles ->
                showGate?.await()
                if (showFails) error("BLE failure")
                if (hands) shown += angles
                hands
            },
            restoreHands = {
                if (restoreFails) error("BLE failure")
                restored++
            },
            log = { log += it },
            phoneInUse = { inUse },
            pressWaiting = { pressWaits },
        )
    }

    @Test
    fun existingCardsAreSeededAndNewNotificationUsesOnePattern() = runTest {
        val f = Fixture(this)
        f.relay.configure(selected)
        f.relay.listenerConnected(listOf(event("old")))
        f.relay.posted(event("old"))
        f.relay.posted(event())
        runCurrent()
        assertTrue(f.relay.working)
        assertEquals(mapOf(201L to listOf(150L, 100L, 150L)), MessagePack.decode(f.first.packets.single()))
        advanceUntilIdle()
        assertFalse(f.relay.working)
        f.elapsed = 10_000
        f.relay.posted(event())
        advanceUntilIdle()
        assertEquals(1, f.first.packets.size)
    }

    @Test
    fun disconnectAndSettingsChangeCancelPendingWorkWithoutReplay() = runTest {
        val f = Fixture(this)
        f.relay.configure(selected)
        f.relay.listenerConnected(emptyList())
        f.first.gate = CompletableDeferred()
        f.relay.posted(event())
        runCurrent()
        f.relay.listenerDisconnected()
        f.first.gate?.complete(Unit)
        advanceUntilIdle()
        // A write already under way finishes (cancelling it half way closes the GATT link); nothing is replayed.
        assertEquals(1, f.first.packets.size)
        assertEquals(0, f.failures)
        f.relay.listenerConnected(listOf(event()))
        f.relay.posted(event("new"))
        f.relay.configure(selected.copy(enabled = false))
        advanceUntilIdle()
        assertEquals(1, f.first.packets.size)
    }

    @Test
    fun savingSettingsThatDidNotChangeLeavesPendingWorkAlone() = runTest {
        val f = Fixture(this)
        f.relay.configure(selected)
        f.relay.listenerConnected(emptyList())
        f.ready = false
        f.relay.posted(event("waits"))
        advanceTimeBy(1_000)
        f.relay.configure(selected)
        f.ready = true
        advanceUntilIdle()
        assertEquals(1, f.first.packets.size)

        // A real change still ends what was waiting.
        f.ready = false
        f.elapsed = 10_000
        f.relay.posted(event("dropped"))
        advanceTimeBy(1_000)
        f.relay.configure(selected.copy(handSeconds = 5))
        f.ready = true
        advanceUntilIdle()
        assertEquals(1, f.first.packets.size)
    }

    @Test
    fun sessionChangeAndPermissionRevocationRejectStaleWork() = runTest {
        val f = Fixture(this)
        f.relay.configure(selected)
        f.relay.listenerConnected(emptyList())
        f.relay.posted(event())
        f.target = Watch()
        advanceUntilIdle()
        assertTrue(f.first.packets.isEmpty())
        assertTrue(f.target!!.packets.isEmpty())
        f.elapsed = 10_000
        f.relay.posted(event("permission"))
        f.granted = false
        advanceUntilIdle()
        assertTrue(f.target!!.packets.isEmpty())
    }

    @Test
    fun missingCommandSettingsChangeAndQuietHoursDropEvents() = runTest {
        val f = Fixture(this)
        f.relay.configure(selected)
        f.relay.listenerConnected(emptyList())
        f.first.supported = false
        f.relay.posted(event("unsupported"))
        f.first.supported = true
        f.ready = false
        f.relay.posted(event("busy"))
        f.ready = true
        f.dnd = true
        f.relay.posted(event("dnd"))
        f.dnd = false
        f.relay.configure(selected.copy(quietHours = QuietHours(true)))
        f.minute = 23 * 60
        f.relay.posted(event("night"))
        f.minute = 12 * 60
        // The held "busy" one was dropped by the settings change, but it has used the flood window.
        f.elapsed = 10_000
        f.relay.posted(event("fresh"))
        advanceUntilIdle()
        assertEquals(1, f.first.packets.size)
    }

    @Test
    fun busyWatchHoldsTheNewestNotificationBrieflyInsteadOfDroppingIt() = runTest {
        val f = Fixture(this)
        f.relay.configure(selected)
        f.relay.listenerConnected(emptyList())
        f.ready = false
        f.relay.posted(event("waits"))
        advanceTimeBy(2_000)
        assertTrue(f.first.packets.isEmpty())
        f.ready = true
        advanceUntilIdle()
        assertEquals(1, f.first.packets.size)

        // Still busy after the hold time: dropped with a reason, nothing sent later.
        f.ready = false
        f.elapsed = 20_000
        f.relay.posted(event("late"))
        advanceUntilIdle()
        f.ready = true
        advanceUntilIdle()
        assertEquals(1, f.first.packets.size)
        assertTrue(f.log.last().endsWith("watch stayed busy for 10 s"))

        // Read on the phone while waiting: not sent any more.
        f.ready = false
        f.elapsed = 40_000
        f.relay.posted(event("read"))
        f.relay.removed("read")
        f.ready = true
        advanceUntilIdle()
        assertEquals(1, f.first.packets.size)
    }

    @Test
    fun reasonsAreLoggedWithoutNamingTheAppAndNotRepeated() = runTest {
        val f = Fixture(this)
        f.relay.configure(selected)
        f.relay.listenerConnected(emptyList())
        f.target = null
        f.relay.posted(event("a"))
        f.relay.posted(event("b"))
        f.relay.posted(NotificationEvent("other", "c", 1))
        assertEquals(listOf("Notification from a selected app not forwarded: watch not connected"), f.log)
        assertTrue(f.log.none { "chat" in it })
    }

    @Test
    fun failedBluetoothWriteIsReportedOnceAndNotRetried() = runTest {
        val f = Fixture(this)
        f.relay.configure(selected)
        f.relay.listenerConnected(emptyList())
        f.first.fail = true
        f.relay.posted(event())
        advanceUntilIdle()
        f.elapsed = 10_000
        f.relay.posted(event())
        advanceUntilIdle()
        assertEquals(1, f.failures)
        assertFalse(f.relay.working)
    }

    @Test
    fun aFailedHandsWriteEndsTheConnectionAndNotTheApp() = runTest {
        val f = Fixture(this, hands = true)
        f.relay.configure(selected)
        f.relay.listenerConnected(emptyList())
        f.showFails = true
        f.relay.posted(event())
        advanceUntilIdle()
        assertEquals(1, f.failures)
        assertEquals(0, f.restored)
        assertFalse(f.relay.working)

        // The same when the dial is put back.
        f.showFails = false
        f.restoreFails = true
        f.elapsed = 10_000
        f.relay.posted(event("two"))
        advanceUntilIdle()
        assertEquals(1, f.shown.size)
        assertEquals(2, f.failures)
        assertFalse(f.relay.working)
    }

    @Test
    fun aStopDuringTheHandsWriteLetsItFinishAndPutsTheDialBack() = runTest {
        val f = Fixture(this, hands = true)
        f.relay.configure(selected)
        f.relay.listenerConnected(emptyList())
        f.showGate = CompletableDeferred()
        f.relay.posted(event())
        advanceTimeBy(2_000)
        assertTrue(f.shown.isEmpty())
        f.relay.cancelPending()
        runCurrent()
        f.showGate?.complete(Unit)
        advanceUntilIdle()
        // Cancelled half way, the write would have closed the link.
        assertEquals(1, f.shown.size)
        assertEquals(1, f.restored)
        assertEquals(0, f.failures)
        assertFalse(f.relay.working)
    }

    @Test
    fun aRingingCallKeepsItsHandsWhenANotificationIsForwarded() = runTest {
        val f = Fixture(this, hands = true)
        f.relay.configure(selected.copy(callsEnabled = true, callHourHand = 12, callMinuteHand = 6))
        f.relay.listenerConnected(emptyList())
        f.ringing = true
        f.relay.callStateChanged(true)
        advanceTimeBy(1_000)
        assertEquals(listOf(HandTarget(12, 6).angles()), f.shown)

        // Forwarded between the call's pulses: it pulses, but neither shows its hands nor puts the dial back.
        f.relay.posted(event())
        advanceTimeBy(1_500)
        assertEquals(2, f.first.packets.size)
        advanceTimeBy(20_000)
        assertEquals(listOf(HandTarget(12, 6).angles()), f.shown)
        assertEquals(0, f.restored)

        f.ringing = false
        f.relay.callStateChanged(false)
        advanceUntilIdle()
        assertEquals(1, f.restored)
        assertFalse(f.relay.working)
    }

    @Test
    fun aNotificationDuringTheHandsOfAnEarlierOneTakesOverTheDisplay() = runTest {
        val f = Fixture(this, hands = true)
        f.relay.configure(selected.copy(apps = mapOf("chat" to 2, "mail" to 5), handSeconds = 30))
        f.relay.listenerConnected(emptyList())
        f.relay.posted(event())
        advanceTimeBy(8_000)
        assertEquals(listOf(HandTarget(hour = 2).angles()), f.shown)

        // The hands of the first are no write: the next one pulses at once and shows its own after that.
        f.elapsed = 8_000
        f.relay.posted(NotificationEvent("mail", "two", 1))
        runCurrent()
        assertEquals(2, f.first.packets.size)
        advanceTimeBy(2_000)
        assertEquals(listOf(HandTarget(hour = 2).angles(), HandTarget(hour = 5).angles()), f.shown)

        // The dial goes back once: not when the time of the first is over, but after that of the last.
        advanceTimeBy(25_000)
        assertEquals(0, f.restored)
        assertTrue(f.relay.working)
        advanceUntilIdle()
        assertEquals(1, f.restored)
        assertFalse(f.relay.working)
        assertTrue(f.log.none { "busy" in it })
    }

    @Test
    fun aNotificationWaitsForThePulsesOfTheOneBeforeButNotForItsHands() = runTest {
        val f = Fixture(this, hands = true)
        f.relay.configure(selected.copy(apps = mapOf("chat" to 9), handSeconds = 30))
        f.relay.listenerConnected(emptyList())
        f.relay.posted(event())
        advanceTimeBy(1_000)
        f.elapsed = 10_000
        f.relay.posted(event("two"))
        runCurrent()
        // Nine pulses take more than two seconds: the next ones must not start in the middle of them.
        assertEquals(1, f.first.packets.size)
        advanceTimeBy(2_000)
        assertEquals(2, f.first.packets.size)
        advanceUntilIdle()
        assertEquals(2, f.shown.size)
        assertEquals(1, f.restored)
    }

    @Test
    fun aCallDuringTheHandsOfANotificationPulsesAndTakesOverTheDisplay() = runTest {
        val f = Fixture(this, hands = true)
        f.relay.configure(selected.copy(handSeconds = 30, callsEnabled = true, callHourHand = 12, callMinuteHand = 6))
        f.relay.listenerConnected(emptyList())
        f.relay.posted(event())
        advanceTimeBy(2_000)
        f.ringing = true
        f.relay.callStateChanged(true)
        advanceTimeBy(1_000)
        assertEquals(2, f.first.packets.size)
        assertEquals(listOf(HandTarget(hour = 2).angles(), HandTarget(12, 6).angles()), f.shown)

        // The notification's time is over while the phone still rings: the call's hands stay.
        advanceTimeBy(40_000)
        assertEquals(0, f.restored)
        f.ringing = false
        f.relay.callStateChanged(false)
        advanceUntilIdle()
        assertEquals(1, f.restored)
        assertFalse(f.relay.working)
    }

    @Test
    fun aPressPutsTheDialBackBeforeTheTimeOfTheHandsIsOver() = runTest {
        val f = Fixture(this, hands = true)
        f.relay.configure(selected.copy(handSeconds = 30))
        f.relay.listenerConnected(emptyList())
        f.relay.posted(event())
        advanceTimeBy(2_000)
        assertEquals(1, f.shown.size)
        assertEquals(0, f.restored)
        f.relay.endHands()
        runCurrent()
        assertEquals(1, f.restored)
        assertFalse(f.relay.working)
        advanceUntilIdle()
        assertEquals(1, f.restored)

        // Only those hands: the next notification shows its own.
        f.elapsed = 40_000
        f.relay.posted(event("two"))
        advanceUntilIdle()
        assertEquals(2, f.shown.size)
        assertEquals(2, f.restored)
    }

    @Test
    fun aPressDuringThePulsesLetsThemFinishAndLeavesOutTheHands() = runTest {
        val f = Fixture(this, hands = true)
        f.relay.configure(selected.copy(apps = mapOf("chat" to 11)))
        f.relay.listenerConnected(emptyList())
        f.relay.posted(event())
        advanceTimeBy(100)
        f.relay.endHands()
        runCurrent()
        assertTrue(f.relay.working)
        advanceUntilIdle()
        // Eleven go out as two patterns; the second one still comes.
        assertEquals(2, f.first.packets.size)
        assertTrue(f.shown.isEmpty())
        assertEquals(0, f.restored)
        assertFalse(f.relay.working)
    }

    @Test
    fun aPressDuringTheHandsWritePutsTheDialBackRightAfterIt() = runTest {
        val f = Fixture(this, hands = true)
        f.relay.configure(selected.copy(handSeconds = 30))
        f.relay.listenerConnected(emptyList())
        f.showGate = CompletableDeferred()
        f.relay.posted(event())
        advanceTimeBy(2_000)
        f.relay.endHands()
        runCurrent()
        assertTrue(f.relay.working)
        f.showGate?.complete(Unit)
        runCurrent()
        assertEquals(1, f.shown.size)
        assertEquals(1, f.restored)
        assertFalse(f.relay.working)
    }

    @Test
    fun aPressWhileTheNextNotificationPulsesEndsTheHandsOfTheFirst() = runTest {
        val f = Fixture(this, hands = true)
        f.relay.configure(selected.copy(apps = mapOf("chat" to 2, "mail" to 5), handSeconds = 30))
        f.relay.listenerConnected(emptyList())
        f.relay.posted(event())
        advanceTimeBy(8_000)
        f.elapsed = 8_000
        f.relay.posted(NotificationEvent("mail", "two", 1))
        advanceTimeBy(100)
        f.relay.endHands()
        runCurrent()
        assertEquals(1, f.restored)
        advanceUntilIdle()
        assertEquals(listOf(HandTarget(hour = 2).angles()), f.shown)
        assertEquals(1, f.restored)
        assertFalse(f.relay.working)
    }

    @Test
    fun aNotificationComesAfterAPressThatWaitsForTheWatch() = runTest {
        val f = Fixture(this)
        f.relay.configure(selected)
        f.relay.listenerConnected(emptyList())
        f.pressWaits = true
        f.relay.posted(event())
        advanceTimeBy(1_000)
        assertTrue(f.first.packets.isEmpty())
        f.pressWaits = false
        advanceUntilIdle()
        assertEquals(1, f.first.packets.size)
    }

    @Test
    fun aPressLeavesTheHandsOfARingingCall() = runTest {
        val f = Fixture(this, hands = true)
        f.relay.configure(selected.copy(callsEnabled = true, callHourHand = 12, callMinuteHand = 6))
        f.relay.listenerConnected(emptyList())
        f.ringing = true
        f.relay.callStateChanged(true)
        advanceTimeBy(1_000)
        f.relay.endHands()
        advanceTimeBy(5_000)
        assertEquals(1, f.shown.size)
        assertEquals(0, f.restored)
        // It goes on vibrating as well.
        assertTrue(f.first.packets.size > 1)
        f.ringing = false
        f.relay.callStateChanged(false)
        advanceUntilIdle()
        assertEquals(1, f.restored)
    }

    @Test
    fun weekdayScheduleIsRecheckedBeforeSendingAndDroppedEventsAreNotReplayed() = runTest {
        val f = Fixture(this)
        f.relay.configure(selected.copy(quietHours = QuietHours(true, weekdayMask = 1 shl 7)))
        f.relay.listenerConnected(emptyList())
        f.day = 7
        f.minute = 22 * 60 - 1
        f.relay.posted(event())
        f.minute = 22 * 60
        advanceUntilIdle()
        assertTrue(f.first.packets.isEmpty())
        f.day = 1
        f.minute = 6 * 60
        f.relay.posted(event("overnight"))
        advanceUntilIdle()
        assertTrue(f.first.packets.isEmpty())
        f.minute = 7 * 60
        f.elapsed = 10_000
        f.relay.posted(event("overnight"))
        advanceUntilIdle()
        assertTrue(f.first.packets.isEmpty())
        f.relay.posted(event("fresh"))
        advanceUntilIdle()
        assertEquals(1, f.first.packets.size)
    }

    @Test
    fun weekdayPreferencesPreserveDailyUpgradesAndEmptySelections() {
        val options = TestPreferences()
        options.values["quiet.enabled"] = true
        val store = NotificationSettingsStore(TestPreferences().instance, options.instance)
        assertEquals(QuietHours(true), store.load().quietHours)
        for (mask in listOf(1 shl 5, 0, QuietHours.EVERY_DAY)) {
            val settings = selected.copy(quietHours = QuietHours(true, weekdayMask = mask))
            store.save(settings)
            assertEquals(settings, store.load())
        }
        for (invalid in listOf(-1, 1, 255, 256)) {
            options.values["quiet.days"] = invalid
            assertEquals(QuietHours.EVERY_DAY, store.load().quietHours.weekdayMask)
        }
    }

    @Test
    fun callOptionsAreOptInAndRoundTripAlongsideAppRules() {
        val options = TestPreferences()
        val store = NotificationSettingsStore(TestPreferences().instance, options.instance)
        assertFalse(store.load().callsEnabled)
        val value = selected.copy(callsEnabled = true, callPulses = 9)
        store.save(value)
        assertEquals(value, store.load())
        options.values["calls.pulses"] = 10
        assertEquals(2, store.load().callPulses)
    }

    @Test
    fun oldAppSelectionsSurviveAndOptionsRoundTripWithoutNotificationContent() {
        val apps = TestPreferences()
        apps.values["chat"] = 3
        apps.values["long"] = 9
        apps.values["bad"] = 13
        val options = TestPreferences()
        val store = NotificationSettingsStore(apps.instance, options.instance)
        assertEquals(mapOf("chat" to 3, "long" to 9), store.load().apps)
        assertFalse(store.load().enabled)
        val settings = selected.copy(
            followPhoneDnd = false,
            skipWhilePhoneInUse = true,
            includeSilent = true,
            quietHours = QuietHours(true, 30, 120),
        )
        store.save(settings)
        assertEquals(settings, NotificationSettingsStore(apps.instance, options.instance).load())
        store.save(settings.copy(apps = emptyMap()))
        assertTrue(store.load().apps.isEmpty())
        assertFalse("bad" in apps.values)
        options.values["quiet.start"] = -1
        options.values["quiet.end"] = 5000
        assertEquals(QuietHours(true), store.load().quietHours)
    }

    @Test
    fun oldPulsesBecomeTheNumberAndAppsWithoutHandsGoOnShowingNone() {
        val apps = TestPreferences()
        apps.values["beer"] = 1
        apps.values["mail"] = 2
        apps.values["plain"] = 3
        val options = TestPreferences()
        // Settings from before the app number: pulses and hour hand apart, rules with an hour of their own.
        options.values["hands.v1"] = "beer\t11,11\nmail\t12,0\ngone\t4,4"
        options.values["people.v1"] = "beer\tLater\t5,7\nbeer\tCheers\t11,2\ngone\tAnna\t4,1"
        val store = NotificationSettingsStore(apps.instance, options.instance)
        val loaded = store.load()
        // The watch pulses as often as before; the hour hands of old are gone.
        assertEquals(mapOf("beer" to 1, "mail" to 2, "plain" to 3), loaded.apps)
        assertEquals(mapOf("beer" to HandTarget(1, 11)), loaded.hands)
        assertEquals(mapOf("beer" to mapOf("Later" to HandTarget(1, 7), "Cheers" to HandTarget(1, 2))), loaded.people)
        // "plain" had neither hands nor rules and still only pulses; "mail" had an hour hand and shows its number.
        assertEquals(setOf("plain"), loaded.handsOff)
        assertNull(loaded.handsFor("plain", emptyList()))
        assertEquals(HandTarget(hour = 2), loaded.handsFor("mail", emptyList()))
        // Saved in the order of the minute hand, and read back the same.
        store.save(loaded)
        assertEquals("beer\tCheers\t1,2\nbeer\tLater\t1,7", options.values["people.v1"])
        assertEquals(listOf("Cheers", "Later"), store.load().people.getValue("beer").keys.toList())
        assertEquals(loaded.copy(people = store.load().people), store.load())
        // Saved with the app number, an app without a minute hand or rules keeps showing its number.
        store.save(loaded.copy(handsOff = emptySet()))
        assertTrue(store.load().handsOff.isEmpty())
    }

    @Test
    fun rulesAreKeptAsPlainTextOrRegularExpression() {
        val apps = TestPreferences()
        apps.values["chat"] = 2
        val options = TestPreferences()
        // Saved before rules could be regular expressions: all plain text, special characters and all.
        options.values["hands.number"] = true
        options.values["people.v1"] = "chat\t[JIRA]\t2,1\nchat\tAnna\t2,2"
        val store = NotificationSettingsStore(apps.instance, options.instance)
        assertTrue(store.load().regexRules.isEmpty())
        assertEquals(setOf("[JIRA]", "Anna"), store.load().people.getValue("chat").keys)
        val mixed = store.load().copy(regexRules = mapOf("chat" to setOf("Anna")))
        store.save(mixed)
        assertEquals("chat\t[JIRA]", options.values["people.text.v1"])
        assertEquals(mixed, store.load())
        // Once saved, a rule that is not listed as plain text is a regular expression.
        options.values.remove("people.text.v1")
        assertEquals(mapOf("chat" to setOf("[JIRA]", "Anna")), store.load().regexRules)
    }

    @Test
    fun aRuleWithAPastedLineBreakIsStillThereAfterAReload() {
        val store = NotificationSettingsStore(TestPreferences().instance, TestPreferences().instance)
        store.save(
            selected.copy(
                people = mapOf("chat" to mapOf("Anna\rSchmidt" to HandTarget(2, 3))),
                callRules = mapOf("Bob\r\nMiller" to 4),
            ),
        )
        assertEquals(mapOf("Anna Schmidt" to HandTarget(2, 3)), store.load().people["chat"])
        assertTrue(store.load().regexRules.isEmpty())
        assertEquals(mapOf("Bob  Miller" to 4), store.load().callRules)
    }

    @Test
    fun theRuleThatFitsANotificationMovesTheHands() = runTest {
        val watch = Watch()
        val shown = mutableListOf<HandAngles>()
        var now = 0L
        val relay = NotificationRelay(
            NotificationSettingsStore(TestPreferences().instance, TestPreferences().instance),
            "self", this, { watch }, { true }, { true }, { now },
            { LocalDate.of(2026, 11, 9).atTime(12, 0) },
            { false }, {},
            showHands = {
                shown += it
                true
            },
        )
        relay.configure(
            selected.copy(
                people = mapOf("chat" to mapOf("An+a" to HandTarget(2, 5), "Bob" to HandTarget(2, 7))),
                regexRules = mapOf("chat" to setOf("An+a")),
            ),
        )
        relay.listenerConnected(emptyList())
        relay.posted(NotificationEvent("chat", "one", 1, senders = listOf("Annna"), body = "hi"))
        advanceUntilIdle()
        assertEquals(listOf(HandTarget(2, 5).angles()), shown)
        now += 60_000
        // Neither name fits here; the rule is found in the text.
        relay.posted(NotificationEvent("chat", "two", 2, senders = listOf("Carl"), body = "from Bob"))
        advanceUntilIdle()
        assertEquals(listOf(HandTarget(2, 5).angles(), HandTarget(2, 7).angles()), shown)
    }

    @Test
    fun aNumberAboveOnePatternIsSentAsTwo() = runTest {
        val f = Fixture(this)
        f.relay.configure(selected.copy(apps = mapOf("chat" to 11)))
        f.relay.listenerConnected(emptyList())
        f.relay.posted(event())
        advanceUntilIdle()
        val pulses = f.first.packets.map { ((MessagePack.decode(it) as Map<*, *>)[201L] as List<*>).size / 2 + 1 }
        assertEquals(listOf(6, 5), pulses)
    }

    @Test
    fun phoneInUseStopsNotificationsOnlyWhenSwitchedOn() = runTest {
        val f = Fixture(this)
        f.relay.configure(selected)
        f.relay.listenerConnected(emptyList())
        f.inUse = true
        f.relay.posted(event("off"))
        advanceUntilIdle()
        assertEquals(1, f.first.packets.size)

        f.relay.configure(selected.copy(skipWhilePhoneInUse = true))
        f.elapsed = 10_000
        f.relay.posted(event("on"))
        advanceUntilIdle()
        assertEquals(1, f.first.packets.size)
        assertTrue(f.log.last().endsWith("phone is in use"))

        // The flood limit is not used up by a skipped one.
        f.inUse = false
        f.elapsed = 10_001
        f.relay.posted(event("after"))
        advanceUntilIdle()
        assertEquals(2, f.first.packets.size)
    }

    @Test
    fun phoneComingIntoUseEndsAWaitingNotificationAndSkipsReminders() = runTest {
        val f = Fixture(this)
        f.relay.configure(selected.copy(skipWhilePhoneInUse = true, remindMinutes = 1, remindTimes = 2))
        f.relay.listenerConnected(emptyList())
        f.ready = false
        f.relay.posted(event("waits"))
        advanceTimeBy(2_000)
        f.inUse = true
        f.ready = true
        advanceTimeBy(1_000)
        assertTrue(f.first.packets.isEmpty())
        assertTrue(f.log.last().endsWith("phone came into use while waiting"))

        f.inUse = false
        f.elapsed = 10_000
        f.relay.posted(event("sent"))
        runCurrent()
        advanceTimeBy(5_000)
        assertEquals(1, f.first.packets.size)
        f.inUse = true
        advanceTimeBy(60_000)
        assertEquals(1, f.first.packets.size)
        f.inUse = false
        advanceUntilIdle()
        assertEquals(2, f.first.packets.size)
    }

    @Test
    fun remindersGoOnAfterAReconnectAndAnUnrelatedSettingsChange() = runTest {
        val f = Fixture(this)
        val reminding = selected.copy(remindMinutes = 5, remindTimes = 3)
        f.relay.configure(reminding)
        f.relay.listenerConnected(emptyList())
        f.relay.posted(event())
        advanceTimeBy(120_000)
        assertEquals(1, f.first.packets.size)

        // The link dropped and came back (a new session), and the app got another number meanwhile.
        val reconnected = Watch()
        f.target = reconnected
        f.relay.configure(reminding.copy(apps = mapOf("chat" to 3)))
        advanceTimeBy(181_000)
        val pattern = (MessagePack.decode(reconnected.packets.single()) as Map<*, *>)[201L] as List<*>
        assertEquals(3, pattern.size / 2 + 1)

        // A round that falls while the watch is away is left out; the next one comes.
        f.target = null
        advanceTimeBy(300_000)
        f.target = reconnected
        advanceTimeBy(300_000)
        assertEquals(2, reconnected.packets.size)
        advanceUntilIdle()
        assertEquals(2, reconnected.packets.size)

        // Changing the reminders themselves ends the ones under way.
        f.elapsed = 10_000
        f.relay.posted(event("two"))
        runCurrent()
        assertEquals(3, reconnected.packets.size)
        f.relay.configure(reminding.copy(apps = mapOf("chat" to 3), remindTimes = 5))
        advanceUntilIdle()
        assertEquals(3, reconnected.packets.size)
    }

    @Test
    fun aNotificationWaitsForThePulsesOfAReminderRound() = runTest {
        val f = Fixture(this)
        // Above one pattern: the round takes two writes with a pause between them.
        f.relay.configure(selected.copy(apps = mapOf("chat" to 9), remindMinutes = 5, remindTimes = 1))
        f.relay.listenerConnected(emptyList())
        f.relay.posted(event())
        advanceTimeBy(299_000)
        val before = f.first.packets.size
        assertFalse(f.relay.working)
        while (f.first.packets.size == before) advanceTimeBy(10)
        assertTrue(f.relay.working)

        f.elapsed = 300_000
        f.relay.posted(event("two"))
        runCurrent()
        assertEquals(before + 1, f.first.packets.size)
        assertTrue(f.log.none { it.contains("waited") })
        advanceTimeBy(10_000)
        assertTrue(f.log.any { it.contains("waited") })
        assertEquals(before * 3, f.first.packets.size)
        advanceUntilIdle()
        assertFalse(f.relay.working)
    }

    @Test
    fun phoneInUseChangesNothingWhileSwitchedOff() = runTest {
        val f = Fixture(this)
        f.relay.configure(selected.copy(remindMinutes = 1, remindTimes = 1))
        f.relay.listenerConnected(emptyList())
        f.inUse = true
        f.ready = false
        f.relay.posted(event("waits"))
        advanceTimeBy(2_000)
        f.ready = true
        advanceTimeBy(5_000)
        assertEquals(1, f.first.packets.size)
        advanceUntilIdle()
        assertEquals(2, f.first.packets.size)
    }
}
