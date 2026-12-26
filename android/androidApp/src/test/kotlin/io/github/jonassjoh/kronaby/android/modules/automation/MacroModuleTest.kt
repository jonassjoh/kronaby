package io.github.jonassjoh.kronaby.android.modules.automation

import io.github.jonassjoh.kronaby.android.app.LabState
import io.github.jonassjoh.kronaby.android.modules.ModuleEnvironment
import io.github.jonassjoh.kronaby.android.persistence.ModuleConfiguration
import io.github.jonassjoh.kronaby.android.persistence.TestPreferences
import io.github.jonassjoh.kronaby.android.persistence.WatchActionStore
import io.github.jonassjoh.kronaby.core.actions.ActionAssignment
import io.github.jonassjoh.kronaby.core.actions.ActionTrigger
import io.github.jonassjoh.kronaby.core.actions.WatchAction
import io.github.jonassjoh.kronaby.core.compatibility.DeviceInformation
import io.github.jonassjoh.kronaby.core.connection.SessionState
import io.github.jonassjoh.kronaby.core.connection.WatchSession
import io.github.jonassjoh.kronaby.core.connection.WatchTransport
import io.github.jonassjoh.kronaby.core.protocol.MessagePack
import io.github.jonassjoh.kronaby.core.protocol.WatchButton
import io.github.jonassjoh.kronaby.core.protocol.WatchButtonEvent
import io.github.jonassjoh.kronaby.core.protocol.WatchGesture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class MacroModuleTest {
    @Test
    fun aStepWaitsForTheWatchToFinishTheStepBefore() = runTest {
        val fixture = Fixture(backgroundScope, pauseSeconds = 0)
        fixture.connect()
        // The first step leaves the watch busy, as a hand display does while it writes.
        fixture.busyAfter = WatchAction.DICE
        fixture.press()
        runCurrent()
        assertEquals(listOf(WatchAction.DICE), fixture.ran)

        advanceTimeBy(2_000)
        assertEquals(listOf(WatchAction.DICE), fixture.ran)

        fixture.busy = false
        advanceTimeBy(200)
        assertEquals(listOf(WatchAction.DICE, WatchAction.STOPWATCH), fixture.ran)
        assertTrue(fixture.logged.isEmpty())
    }

    @Test
    fun aWatchThatStaysBusyDelaysAStepOnlyForATimeAndIsLogged() = runTest {
        val fixture = Fixture(backgroundScope, pauseSeconds = 1)
        fixture.connect()
        fixture.busyAfter = WatchAction.DICE
        fixture.press()
        advanceTimeBy(10_900)
        assertEquals(listOf(WatchAction.DICE), fixture.ran)

        advanceTimeBy(200)
        assertEquals(listOf(WatchAction.DICE, WatchAction.STOPWATCH), fixture.ran)
        assertEquals(listOf("Macro step STOPWATCH: watch still busy"), fixture.logged)
    }

    private class Fixture(scope: CoroutineScope, pauseSeconds: Int) {
        val ran = mutableListOf<WatchAction>()
        val logged = mutableListOf<String>()
        var busy = false
        var busyAfter: WatchAction? = null
        private val trigger = ActionTrigger(WatchButton.TOP, WatchGesture.PRESS)
        private val environment = ModuleEnvironment(
            state = MutableStateFlow(LabState(connection = SessionState.READY)),
            scope = scope,
            busy = { busy },
            disconnecting = { false },
            execute = { _, block ->
                block()
                true
            },
            changed = {},
            report = {},
            reportResource = {},
            log = { logged += it },
            failConnection = {},
            runAction = { step ->
                ran += step
                if (step == busyAfter) busy = true
                true
            },
        )
        private val module = MacroModule(environment)
        private val session = WatchSession(Transport()) {}

        init {
            val store = WatchActionStore(TestPreferences().instance)
            store.edit(
                write = ModuleConfiguration {
                    it.string("macro.steps", "DICE,STOPWATCH")
                    it.integer("macro.pause", pauseSeconds)
                },
            )
            module.load(store)
        }

        suspend fun connect() {
            session.connect()
            module.bind(session)
        }

        fun press() = module.onEvent(
            WatchButtonEvent(trigger.button.wireId, trigger.gesture.wireId),
            ActionAssignment(trigger, WatchAction.MACRO),
        )
    }

    private class Transport : WatchTransport {
        override var isConnected = false
        override val deviceInformation = DeviceInformation(null, null)
        private val responses = ArrayDeque(
            listOf(
                MessagePack.encode(mapOf(0 to mapOf(200 to "button"))),
                MessagePack.encode(mapOf(0 to null)),
            ),
        )
        override suspend fun connect() {
            isConnected = true
        }
        override suspend fun writeCommand(bytes: ByteArray) {}
        override suspend fun readCommand() = responses.removeFirst()
        override fun close() {
            isConnected = false
        }
    }
}
