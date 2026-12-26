package io.github.jonassjoh.kronaby.android.schedules

import io.github.jonassjoh.kronaby.android.R
import io.github.jonassjoh.kronaby.android.persistence.ModuleConfiguration
import io.github.jonassjoh.kronaby.android.persistence.ModulePreferenceWriter
import io.github.jonassjoh.kronaby.android.persistence.ModulePreferences
import io.github.jonassjoh.kronaby.core.connection.WatchCommandClient
import io.github.jonassjoh.kronaby.core.protocol.MessagePack
import io.github.jonassjoh.kronaby.core.protocol.WatchCommand
import io.github.jonassjoh.kronaby.core.schedules.MovingReminder
import io.github.jonassjoh.kronaby.core.schedules.WatchQuietHours
import io.github.jonassjoh.kronaby.core.schedules.WeeklyAlarm
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ScheduleControllerTest {
    private class Preferences : ModulePreferences {
        val values = mutableMapOf<String, Any>()
        var fail = false
        var edits = 0
        override fun boolean(key: String, default: Boolean) = values[key] as? Boolean ?: default
        override fun integer(key: String, default: Int) = values[key] as? Int ?: default
        override fun string(key: String, default: String) = values[key] as? String ?: default
        override fun edit(durable: Boolean, write: ModuleConfiguration) {
            assertTrue(durable)
            if (fail) error("Storage failure")
            val pending = mutableMapOf<String, Any>()
            write.writeTo(object : ModulePreferenceWriter {
                override fun boolean(key: String, value: Boolean) {
                    pending[key] = value
                }
                override fun integer(key: String, value: Int) {
                    pending[key] = value
                }
                override fun string(key: String, value: String) {
                    pending[key] = value
                }
            })
            values.putAll(pending)
            edits++
        }
    }

    private class Watch : WatchCommandClient {
        val packets = mutableListOf<Pair<WatchCommand, ByteArray>>()
        val commands = mutableSetOf(WatchCommand.ALARMS, WatchCommand.STILLNESS)
        var gate: CompletableDeferred<Unit>? = null
        var fail = false
        override fun hasCommand(command: WatchCommand) = command in commands
        override suspend fun send(command: WatchCommand, encode: (Int) -> ByteArray) {
            gate?.await()
            if (fail) error("BLE failure")
            packets += command to encode(if (command == WatchCommand.ALARMS) 301 else 302)
        }
    }

    private class Fixture(scope: TestScope) {
        var eligible = true
        var failures = 0
        val store = Preferences()
        val watch = Watch()
        val controller = ScheduleController(scope, { eligible }, { failures++ })
        init {
            controller.load(store, "first-watch")
            controller.bind(watch)
            controller.ready()
        }
    }

    @Test
    fun watchQuietHoursRequireExplicitSaveAndPersistOnlyAfterWrite() = runTest {
        val f = Fixture(this)
        assertFalse(f.controller.saveQuietHours(WatchQuietHours(true)))
        f.watch.commands += WatchCommand.DO_NOT_DISTURB
        f.controller.ready()
        advanceUntilIdle()
        assertTrue(f.watch.packets.isEmpty())
        assertFalse(f.controller.saveQuietHours(WatchQuietHours(true, 0, 0)))
        f.watch.gate = CompletableDeferred()
        val value = WatchQuietHours(true, 21 * 60, 7 * 60)
        assertTrue(f.controller.saveQuietHours(value))
        runCurrent()
        assertFalse(SchedulePreferences(f.store).quietConfigured())
        f.watch.gate?.complete(Unit)
        advanceUntilIdle()
        assertEquals(mapOf(302L to listOf(true, 21L, 0L, 7L, 0L)), MessagePack.decode(f.watch.packets.single().second))
        assertEquals(value, SchedulePreferences(f.store).quietHours())
        assertTrue(SchedulePreferences(f.store).quietConfigured())
        f.controller.bind(f.watch)
        f.controller.ready()
        advanceUntilIdle()
        assertEquals(1, f.watch.packets.size)
        f.watch.commands += WatchCommand.SHOW_VIEW
        f.controller.ready()
        assertFalse(f.controller.state.value.canSetQuietHours)
    }

    @Test
    fun watchQuietStorageFailurePreservesPreviousSettingsAndCorruptionCannotBeResent() = runTest {
        val f = Fixture(this)
        f.watch.commands += WatchCommand.DO_NOT_DISTURB
        f.controller.ready()
        f.controller.saveQuietHours(WatchQuietHours(true))
        advanceUntilIdle()
        f.store.fail = true
        f.controller.saveQuietHours(WatchQuietHours(false))
        advanceUntilIdle()
        assertTrue(f.controller.state.value.quietHours.enabled)
        assertEquals(R.string.schedule_storage_failed, f.controller.state.value.message)
        assertEquals(0, f.failures)
        f.store.values["schedule.quiet.start"] = -1
        assertFalse(SchedulePreferences(f.store).quietConfigured())
        assertEquals(WatchQuietHours(), SchedulePreferences(f.store).quietHours())
    }

    @Test
    fun openingAndReconnectingNeverWriteDefaultOrSavedSchedules() = runTest {
        val f = Fixture(this)
        advanceUntilIdle()
        assertTrue(f.watch.packets.isEmpty())
        assertEquals(0, f.store.edits)
        val alarms = listOf(WeeklyAlarm(1, 450))
        assertTrue(f.controller.saveAlarms(alarms))
        advanceUntilIdle()
        f.controller.disconnected()
        f.controller.load(f.store, "first-watch")
        f.controller.bind(f.watch)
        f.controller.ready()
        advanceUntilIdle()
        assertEquals(1, f.watch.packets.size)
        assertEquals(alarms, f.controller.state.value.alarms)
        assertEquals(1, f.store.edits)
    }

    @Test
    fun explicitSavesPersistOnlyAfterCompletedWriteAndPreserveOtherSettings() = runTest {
        val f = Fixture(this)
        f.store.values["unrelated"] = "keep"
        val alarms = listOf(WeeklyAlarm(1, 450, WeeklyAlarm.WEEKDAYS), WeeklyAlarm(2, 900, enabled = false))
        f.watch.gate = CompletableDeferred()
        assertTrue(f.controller.saveAlarms(alarms))
        runCurrent()
        assertTrue(f.controller.working)
        assertFalse(SchedulePreferences(f.store).alarmsConfigured())
        assertFalse(f.controller.saveReminder(MovingReminder(true)))
        f.watch.gate?.complete(Unit)
        advanceUntilIdle()
        assertEquals(mapOf(301L to listOf(7L, 30L, 62L)), MessagePack.decode(f.watch.packets.single().second))
        assertEquals(alarms, SchedulePreferences(f.store).alarms())
        assertEquals("keep", f.store.values["unrelated"])
        assertEquals(R.string.schedule_sent, f.controller.state.value.message)
        assertTrue(f.controller.saveReminder(MovingReminder(true)))
        advanceUntilIdle()
        assertEquals(listOf(WatchCommand.ALARMS, WatchCommand.STILLNESS), f.watch.packets.map { it.first })
        assertEquals(alarms, SchedulePreferences(f.store).alarms())
        assertTrue(SchedulePreferences(f.store).reminder().enabled)
    }

    @Test
    fun invalidUnavailableBusyAndStaleRequestsDoNotWrite() = runTest {
        val f = Fixture(this)
        assertFalse(f.controller.saveAlarms(listOf(WeeklyAlarm(1, 0, 0))))
        f.watch.commands.remove(WatchCommand.ALARMS)
        f.controller.ready()
        assertFalse(f.controller.state.value.canSetAlarms)
        assertFalse(f.controller.saveAlarms(emptyList()))
        f.eligible = false
        assertFalse(f.controller.saveReminder(MovingReminder(true)))
        f.eligible = true
        assertTrue(f.controller.saveReminder(MovingReminder(true)))
        f.eligible = false
        advanceUntilIdle()
        assertTrue(f.watch.packets.isEmpty())
        assertEquals(0, f.store.edits)
        assertFalse(f.controller.working)
    }

    @Test
    fun watchSwitchCancelsAnInflightWriteWithoutContaminatingTheNextWatch() = runTest {
        val f = Fixture(this)
        f.watch.gate = CompletableDeferred()
        f.controller.saveAlarms(listOf(WeeklyAlarm(1, 0)))
        runCurrent()
        val nextStore = Preferences()
        val nextWatch = Watch()
        f.controller.load(nextStore, "second-watch")
        f.controller.bind(nextWatch)
        f.controller.ready()
        nextWatch.gate = CompletableDeferred()
        f.controller.saveReminder(MovingReminder(true))
        runCurrent()
        assertTrue(f.controller.working)
        f.watch.gate?.complete(Unit)
        runCurrent()
        assertTrue(f.controller.working)
        nextWatch.gate?.complete(Unit)
        advanceUntilIdle()
        assertTrue(f.watch.packets.isEmpty())
        assertEquals(0, f.store.edits)
        assertTrue(SchedulePreferences(nextStore).reminder().enabled)
        assertFalse(f.controller.state.value.alarmsConfigured)
    }

    @Test
    fun failuresAreNotRetriedAndDoNotClaimLocalSuccess() = runTest {
        val f = Fixture(this)
        f.watch.fail = true
        f.controller.saveAlarms(listOf(WeeklyAlarm(1, 0)))
        advanceUntilIdle()
        assertEquals(1, f.failures)
        assertFalse(f.controller.state.value.alarmsConfigured)
        assertEquals(R.string.schedule_write_uncertain, f.controller.state.value.message)
        assertEquals(0, f.store.edits)
        f.watch.fail = false
        f.store.fail = true
        f.controller.saveReminder(MovingReminder(true))
        advanceUntilIdle()
        assertEquals(1, f.watch.packets.size)
        assertEquals(1, f.failures)
        assertFalse(f.controller.state.value.reminderConfigured)
        assertEquals(R.string.schedule_storage_failed, f.controller.state.value.message)
    }

    @Test
    fun disablingAllAlarmsExplicitlySendsAnEmptyScheduleAndKeepsLocalChoices() = runTest {
        val f = Fixture(this)
        val disabled = listOf(WeeklyAlarm(1, 450, enabled = false))
        f.controller.saveAlarms(disabled)
        advanceUntilIdle()
        assertEquals(mapOf(301L to emptyList<Long>()), MessagePack.decode(f.watch.packets.single().second))
        assertEquals(disabled, f.controller.state.value.alarms)
        f.controller.saveReminder(MovingReminder(false))
        advanceUntilIdle()
        assertEquals(mapOf(302L to listOf(0L, 0L, 0L, 0L)), MessagePack.decode(f.watch.packets.last().second))
    }

    @Test
    fun sameWatchRebindDoesNotLetOldCleanupUnlockTheNewWrite() = runTest {
        val f = Fixture(this)
        f.watch.gate = CompletableDeferred()
        f.controller.saveAlarms(listOf(WeeklyAlarm(1, 0)))
        runCurrent()
        f.controller.disconnected()
        f.controller.bind(f.watch)
        f.controller.ready()
        f.watch.gate = CompletableDeferred()
        f.controller.saveReminder(MovingReminder(true))
        runCurrent()
        assertTrue(f.controller.working)
        f.watch.gate?.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf(WatchCommand.STILLNESS), f.watch.packets.map { it.first })
    }

    @Test
    fun settingsStartUnmanagedASaveManagesThemAndReleaseIsStoredPerWatch() = runTest {
        val f = Fixture(this)
        assertTrue(ManagedSchedule.entries.none(f.controller.state.value::manages))
        assertTrue(f.controller.saveAlarms(listOf(WeeklyAlarm(1, 450))))
        advanceUntilIdle()
        assertTrue(f.controller.state.value.manages(ManagedSchedule.ALARMS))
        assertTrue(SchedulePreferences(f.store).managed(ManagedSchedule.ALARMS))
        assertFalse(f.controller.state.value.manages(ManagedSchedule.REMINDER))
        val written = f.watch.packets.size
        assertTrue(f.controller.release(ManagedSchedule.ALARMS))
        advanceUntilIdle()
        assertEquals(written, f.watch.packets.size)
        assertFalse(f.controller.state.value.manages(ManagedSchedule.ALARMS))
        f.controller.load(Preferences(), "second-watch")
        assertFalse(f.controller.state.value.manages(ManagedSchedule.ALARMS))
        f.controller.load(f.store, "first-watch")
        assertFalse(f.controller.state.value.manages(ManagedSchedule.ALARMS))
    }

    @Test
    fun displayProtocolAndCorruptStoredAlarmsAreNotTreatedAsHybridSchedules() = runTest {
        val f = Fixture(this)
        f.watch.commands += WatchCommand.SHOW_VIEW
        f.controller.ready()
        assertFalse(f.controller.state.value.canSetAlarms)
        assertFalse(f.controller.saveAlarms(listOf(WeeklyAlarm(1, 0))))
        assertFalse(f.controller.saveReminder(MovingReminder(true)))
        val corrupt = Preferences().apply { values["schedule.alarms.configured"] = true }
        f.controller.load(corrupt, "other-watch")
        assertFalse(f.controller.state.value.alarmsConfigured)
        assertEquals(R.string.schedule_invalid_storage, f.controller.state.value.message)
        advanceUntilIdle()
        assertTrue(f.watch.packets.isEmpty())
    }

    @Test
    fun mirroredAlarmIsNotRewrittenWhileTheWatchIsRingingIt() = runTest {
        // Sunday 2026-11-29: Android names the 07:40 alarm at the moment the 07:30 one goes off.
        var now = java.time.LocalDateTime.of(2026, 11, 29, 6, 0)
        // The phone's clock runs with the test's time from the moment [now] was set.
        var setAt = 0L
        var next: java.time.LocalDateTime? = java.time.LocalDateTime.of(2026, 11, 29, 7, 30)
        val watch = Watch()
        val clock = { now.plus(java.time.Duration.ofMillis(testScheduler.currentTime - setAt)) }
        val controller = ScheduleController(this, { true }, {}, nextPhoneAlarm = { next }, now = clock)
        controller.load(Preferences(), "watch")
        controller.bind(watch)
        controller.ready()
        controller.setMirrorPhoneAlarm(true)
        advanceUntilIdle()
        val written = watch.packets.size
        assertTrue(written > 0)

        assertEquals(0L, controller.mirroredAlarmRingingMillis())
        now = java.time.LocalDateTime.of(2026, 11, 29, 7, 30)
        setAt = testScheduler.currentTime
        // Both rounds and the pause between them: 150 s from the alarm's minute.
        assertEquals(150_000L, controller.mirroredAlarmRingingMillis())
        next = java.time.LocalDateTime.of(2026, 11, 29, 7, 40)
        controller.phoneAlarmChanged()
        advanceTimeBy(100_000)
        assertEquals(written, watch.packets.size)
        advanceUntilIdle()
        assertEquals(written + 1, watch.packets.size)
    }

    private fun mirrored(controller: ScheduleController) = controller.state.value.alarms.filter { it.id == 8 }

    @Test
    fun theCopyIsRemovedWhenThePhoneHasNoNextAlarm() = runTest {
        var next: java.time.LocalDateTime? = java.time.LocalDateTime.of(2026, 11, 30, 7, 30)
        val now = java.time.LocalDateTime.of(2026, 11, 29, 6, 0)
        val watch = Watch()
        val controller = ScheduleController(this, { true }, {}, nextPhoneAlarm = { next }, now = { now })
        controller.load(Preferences(), "watch")
        controller.bind(watch)
        controller.ready()
        controller.setMirrorPhoneAlarm(true)
        advanceUntilIdle()
        assertEquals(1, mirrored(controller).size)
        val written = watch.packets.size
        // The phone's alarm is deleted: mirroring stays on, and the copy goes.
        next = null
        controller.phoneAlarmChanged()
        advanceUntilIdle()
        assertEquals(written + 1, watch.packets.size)
        assertTrue(mirrored(controller).isEmpty())
    }

    @Test
    fun aCopyLeftWhileTheWatchWasAwayIsRemovedAtTheNextConnectionEvenAfterARestart() = runTest {
        val next = java.time.LocalDateTime.of(2026, 11, 30, 7, 30)
        val now = java.time.LocalDateTime.of(2026, 11, 29, 6, 0)
        val store = Preferences()
        val watch = Watch()
        val first = ScheduleController(this, { true }, {}, nextPhoneAlarm = { next }, now = { now })
        first.load(store, "watch")
        first.bind(watch)
        first.ready()
        first.setMirrorPhoneAlarm(true)
        advanceUntilIdle()
        assertEquals(1, mirrored(first).size)
        // Away: switched off, the copy stays and slot 8 stays the phone's.
        first.disconnected()
        first.setMirrorPhoneAlarm(false)
        advanceUntilIdle()
        assertTrue(first.state.value.mirrorRemoving)
        val written = watch.packets.size
        // The app restarts before the watch is back.
        val second = ScheduleController(this, { true }, {}, nextPhoneAlarm = { next }, now = { now })
        second.load(store, "watch")
        assertTrue(second.state.value.mirrorRemoving)
        assertEquals(1, mirrored(second).size)
        second.bind(watch)
        second.ready()
        advanceUntilIdle()
        assertEquals(written + 1, watch.packets.size)
        assertTrue(mirrored(second).isEmpty())
        assertFalse(second.state.value.mirrorRemoving)
        assertFalse(SchedulePreferences(store).mirrorRemoving())
    }

    @Test
    fun anOlderCopyWaitingForABusyWatchIsDroppedWhenNothingIsLeftToWrite() = runTest {
        var next: java.time.LocalDateTime? = java.time.LocalDateTime.of(2026, 11, 30, 7, 30)
        val now = java.time.LocalDateTime.of(2026, 11, 29, 6, 0)
        var eligible = false
        val watch = Watch()
        val controller = ScheduleController(this, { eligible }, {}, nextPhoneAlarm = { next }, now = { now })
        controller.load(Preferences(), "watch")
        controller.bind(watch)
        controller.ready()
        // The copy waits while the watch is busy; then the phone's alarm is deleted.
        controller.setMirrorPhoneAlarm(true)
        advanceTimeBy(3_000)
        next = null
        controller.phoneAlarmChanged()
        eligible = true
        advanceUntilIdle()
        assertTrue(watch.packets.isEmpty())
        assertTrue(mirrored(controller).isEmpty())
    }

    @Test
    fun theCopyWaitsForABusyWatchLongerThanAFewSeconds() = runTest {
        val next = java.time.LocalDateTime.of(2026, 11, 30, 7, 30)
        val now = java.time.LocalDateTime.of(2026, 11, 29, 6, 0)
        var eligible = false
        val watch = Watch()
        val controller = ScheduleController(this, { eligible }, {}, nextPhoneAlarm = { next }, now = { now })
        controller.load(Preferences(), "watch")
        controller.bind(watch)
        controller.ready()
        controller.setMirrorPhoneAlarm(true)
        advanceTimeBy(60_000)
        assertTrue(watch.packets.isEmpty())
        eligible = true
        advanceUntilIdle()
        assertEquals(1, mirrored(controller).size)
    }

    @Test
    fun anAlarm8SavedRightAfterTheCopyWasRemovedStays() = runTest {
        val next = java.time.LocalDateTime.of(2026, 11, 30, 7, 30)
        val now = java.time.LocalDateTime.of(2026, 11, 29, 6, 0)
        val watch = Watch()
        val controller = ScheduleController(this, { true }, {}, nextPhoneAlarm = { next }, now = { now })
        controller.load(Preferences(), "watch")
        controller.bind(watch)
        controller.ready()
        controller.setMirrorPhoneAlarm(true)
        advanceUntilIdle()
        controller.setMirrorPhoneAlarm(false)
        runCurrent()
        assertTrue(mirrored(controller).isEmpty())
        // Slot 8 is now an alarm like the others: one saved at once is not taken for the copy.
        assertTrue(controller.saveAlarms(listOf(WeeklyAlarm(8, 600))))
        advanceUntilIdle()
        assertEquals(listOf(WeeklyAlarm(8, 600)), controller.state.value.alarms)
    }

    @Test
    fun aCopyStillOnItsWayWhenThePhoneAlarmIsDeletedIsRemovedOnceItLands() = runTest {
        var next: java.time.LocalDateTime? = java.time.LocalDateTime.of(2026, 11, 30, 7, 30)
        val now = java.time.LocalDateTime.of(2026, 11, 29, 6, 0)
        val watch = Watch()
        val controller = ScheduleController(this, { true }, {}, nextPhoneAlarm = { next }, now = { now })
        controller.load(Preferences(), "watch")
        controller.bind(watch)
        controller.ready()
        watch.gate = CompletableDeferred()
        controller.setMirrorPhoneAlarm(true)
        runCurrent()
        // The copy's write is on its way when the phone's alarm is deleted.
        next = null
        controller.phoneAlarmChanged()
        watch.gate?.complete(Unit)
        advanceUntilIdle()
        assertTrue(mirrored(controller).isEmpty())
    }

    @Test
    fun aPhoneAlarmAWeekOrMoreAwayIsCopiedOnlyOnceItIsLessThanAWeekAway() = runTest {
        // Sunday 2026-11-29, 06:00. The phone's clock runs with the test's time.
        val start = java.time.LocalDateTime.of(2026, 11, 29, 6, 0)
        val clock = { start.plus(java.time.Duration.ofMillis(testScheduler.currentTime)) }
        var next = java.time.LocalDateTime.of(2026, 11, 30, 7, 30)
        val watch = Watch()
        val controller = ScheduleController(this, { true }, {}, nextPhoneAlarm = { next }, now = clock)
        controller.load(Preferences(), "watch")
        controller.bind(watch)
        controller.ready()
        controller.setMirrorPhoneAlarm(true)
        advanceUntilIdle()
        assertEquals(1, mirrored(controller).size)

        // Monday's alarm is deleted. The next one is a dated alarm, Tuesday in nine days at 07:30: as a weekly alarm
        // for Tuesday it would ring this week already, so the old copy goes and no new one is written.
        next = java.time.LocalDateTime.of(2026, 12, 8, 7, 30)
        controller.phoneAlarmChanged()
        advanceTimeBy(java.time.Duration.ofDays(2).toMillis())
        assertTrue(mirrored(controller).isEmpty())
        val written = watch.packets.size

        // Copied once it is less than a week away, without a new report from Android.
        advanceUntilIdle()
        assertEquals(written + 1, watch.packets.size)
        assertEquals(listOf(WeeklyAlarm(8, 7 * 60 + 30, 1 shl 2)), mirrored(controller))
        assertTrue(clock().isAfter(next.minusDays(7)) && clock().isBefore(next.minusDays(6)))
    }

    @Test
    fun aWeeklyPhoneAlarmThatJustWentOffKeepsItsCopyForNextWeek() = runTest {
        var now = java.time.LocalDateTime.of(2026, 11, 29, 6, 0)
        var next = java.time.LocalDateTime.of(2026, 11, 30, 7, 30)
        val watch = Watch()
        val controller = ScheduleController(this, { true }, {}, nextPhoneAlarm = { next }, now = { now })
        controller.load(Preferences(), "watch")
        controller.bind(watch)
        controller.ready()
        controller.setMirrorPhoneAlarm(true)
        advanceUntilIdle()
        val written = watch.packets.size

        // Monday 07:30:02: the phone's weekly alarm rings and Android names next Monday's, just under a week away.
        // Its copy is the one the watch has, so nothing is written or removed.
        now = java.time.LocalDateTime.of(2026, 11, 30, 7, 30, 2)
        next = java.time.LocalDateTime.of(2026, 12, 7, 7, 30)
        controller.phoneAlarmChanged()
        advanceUntilIdle()
        assertEquals(written, watch.packets.size)
        assertEquals(1, mirrored(controller).size)
    }

    @Test
    fun releasedAlarmsAreNotWrittenForThePhoneAlarmAnyMore() = runTest {
        var next = java.time.LocalDateTime.of(2026, 11, 30, 7, 30)
        val now = java.time.LocalDateTime.of(2026, 11, 29, 6, 0)
        val store = Preferences()
        val watch = Watch()
        val controller = ScheduleController(this, { true }, {}, nextPhoneAlarm = { next }, now = { now })
        controller.load(store, "watch")
        controller.bind(watch)
        controller.ready()
        controller.setMirrorPhoneAlarm(true)
        advanceUntilIdle()
        assertEquals(1, mirrored(controller).size)
        val written = watch.packets.size

        // The alarms are left to another app: the copying ends with them, and nothing is written for that.
        assertTrue(controller.release(ManagedSchedule.ALARMS))
        assertEquals(R.string.alarm_mirror_released, controller.state.value.message)
        assertFalse(controller.state.value.mirrorPhoneAlarm)
        assertFalse(SchedulePreferences(store).mirrorPhoneAlarm())
        // Neither a new phone alarm nor a new connection, also after a restart, touches the watch's list.
        next = java.time.LocalDateTime.of(2026, 11, 30, 8, 0)
        controller.phoneAlarmChanged()
        controller.disconnected()
        controller.bind(watch)
        controller.ready()
        advanceUntilIdle()
        val restarted = ScheduleController(this, { true }, {}, nextPhoneAlarm = { next }, now = { now })
        restarted.load(store, "watch")
        restarted.bind(watch)
        restarted.ready()
        advanceUntilIdle()
        assertEquals(written, watch.packets.size)
        assertFalse(restarted.state.value.manages(ManagedSchedule.ALARMS))
        assertFalse(SchedulePreferences(store).managed(ManagedSchedule.ALARMS))

        // Slot 8 stays the phone's: the next save of the alarms, managed again, takes the copy off the watch.
        assertTrue(restarted.state.value.mirrorRemoving)
        assertTrue(restarted.saveAlarms(restarted.state.value.alarms.filterNot { it.id == 8 }))
        advanceUntilIdle()
        assertEquals(written + 1, watch.packets.size)
        assertFalse(restarted.state.value.mirrorRemoving)
        assertTrue(mirrored(restarted).isEmpty())
    }

    @Test
    fun aRemovalThatStillWaitsForTheWatchIsDroppedWhenTheAlarmsAreReleased() = runTest {
        val next = java.time.LocalDateTime.of(2026, 11, 30, 7, 30)
        val now = java.time.LocalDateTime.of(2026, 11, 29, 6, 0)
        val watch = Watch()
        val controller = ScheduleController(this, { true }, {}, nextPhoneAlarm = { next }, now = { now })
        controller.load(Preferences(), "watch")
        controller.bind(watch)
        controller.ready()
        controller.setMirrorPhoneAlarm(true)
        advanceUntilIdle()
        val written = watch.packets.size
        // Away: copying is switched off, then the alarms are released before the watch is back.
        controller.disconnected()
        controller.setMirrorPhoneAlarm(false)
        assertTrue(controller.release(ManagedSchedule.ALARMS))
        assertEquals(R.string.schedule_sent, controller.state.value.message)
        controller.bind(watch)
        controller.ready()
        advanceUntilIdle()
        assertEquals(written, watch.packets.size)
        assertTrue(controller.state.value.mirrorRemoving)
        assertEquals(1, mirrored(controller).size)
    }

    @Test
    fun aCopyTheWatchTakesButThatCannotBeStoredIsNotWrittenOverAndOver() = runTest {
        val next = java.time.LocalDateTime.of(2026, 11, 30, 7, 30)
        val now = java.time.LocalDateTime.of(2026, 11, 29, 6, 0)
        val store = Preferences()
        val watch = Watch()
        val controller = ScheduleController(this, { true }, {}, nextPhoneAlarm = { next }, now = { now })
        controller.load(store, "watch")
        controller.bind(watch)
        controller.ready()
        controller.setMirrorPhoneAlarm(true)
        store.fail = true
        advanceUntilIdle()
        assertTrue(watch.packets.size <= 3)
    }
}
