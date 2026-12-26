package io.github.jonassjoh.kronaby.android.modules.tally

import android.content.SharedPreferences
import io.github.jonassjoh.kronaby.android.R
import io.github.jonassjoh.kronaby.android.app.LabState
import io.github.jonassjoh.kronaby.android.modules.ModuleEnvironment
import io.github.jonassjoh.kronaby.android.persistence.WatchActionStore
import io.github.jonassjoh.kronaby.core.actions.WatchAction
import io.github.jonassjoh.kronaby.core.compatibility.DeviceInformation
import io.github.jonassjoh.kronaby.core.connection.SessionState
import io.github.jonassjoh.kronaby.core.connection.WatchSession
import io.github.jonassjoh.kronaby.core.connection.WatchTransport
import io.github.jonassjoh.kronaby.core.dial.HandAngles
import io.github.jonassjoh.kronaby.core.dial.WatchHandDisplay
import io.github.jonassjoh.kronaby.core.protocol.MessagePack
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TallyModuleLifecycleTest {
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun deactivatingAnIdleModuleDoesNotStartOrRestoreTheDisplay() = runTest {
        val fixture = Fixture(backgroundScope)
        fixture.connect()
        fixture.module.deactivate()
        runCurrent()
        assertFalse(fixture.module.active)
        assertFalse(fixture.display.shown.isCompleted)
        assertFalse(fixture.display.restoring.isCompleted)
    }

    @Test
    fun exitingKeepsTheModuleActiveUntilSavedFaceAndDurableMarkerAreRestored() = runBlocking {
        withTimeout(5000) {
            val scope = CoroutineScope(coroutineContext + SupervisorJob())
            try {
                val fixture = Fixture(scope)
                fixture.connect()
                assertTrue(fixture.module.start())
                fixture.display.shown.await()
                fixture.module.deactivate()
                assertFalse(fixture.module.state.value.counter.active)
                assertTrue(fixture.module.active)
                fixture.display.restoring.await()
                assertEquals(WatchAction.TALLY_COUNTER, fixture.host.value.activeAction)
                assertFalse(fixture.environment.execute(WatchAction.NEXT_DEPARTURE) { error("Display is still owned") })
                assertTrue(fixture.preferences.values["display.restore_time"] == true)
                fixture.display.finish.complete(Unit)
                while (fixture.module.active) yield()
                assertFalse(fixture.module.state.value.restoreRequired)
                assertEquals(false, fixture.preferences.values["display.restore_time"])
                assertTrue(fixture.environment.execute(WatchAction.NEXT_DEPARTURE) {})
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun failedSavedFaceRestorationRetainsDurableRecoveryForReconnect() = runBlocking {
        withTimeout(5000) {
            val scope = CoroutineScope(coroutineContext + SupervisorJob())
            try {
                val fixture = Fixture(scope)
                fixture.connect()
                assertTrue(fixture.module.start())
                fixture.display.shown.await()
                fixture.display.succeeds = false
                fixture.module.deactivate()
                fixture.display.finish.complete(Unit)
                fixture.failed.await()
                assertTrue(fixture.module.state.value.restoreRequired)
                assertEquals(true, fixture.preferences.values["display.restore_time"])
                assertFalse(fixture.module.active)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun aDisplayTakenBySomethingElseKeepsTheCounterOffWithoutFailingTheConnection() = runBlocking {
        withTimeout(5000) {
            val scope = CoroutineScope(coroutineContext + SupervisorJob())
            try {
                val fixture = Fixture(scope)
                fixture.connect()
                fixture.display.available = false
                assertTrue(fixture.module.start())
                while (fixture.module.active) yield()
                assertFalse(fixture.module.state.value.restoreRequired)
                assertEquals(false, fixture.preferences.values["display.restore_time"])
                assertEquals(listOf(R.string.save_blocked_busy), fixture.reported)
                assertFalse(fixture.failed.isCompleted)
                assertFalse(fixture.display.restoring.isCompleted)

                // Free again: the next start shows the counter.
                fixture.display.available = true
                assertTrue(fixture.module.start())
                fixture.display.shown.await()
                assertTrue(fixture.module.active)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test
    fun aCounterThatCanNoLongerBeShownFailsTheConnectionAndKeepsTheRecoveryMarker() = runBlocking {
        withTimeout(5000) {
            val scope = CoroutineScope(coroutineContext + SupervisorJob())
            try {
                val fixture = Fixture(scope)
                fixture.connect()
                assertTrue(fixture.module.start())
                fixture.display.shown.await()
                while (!fixture.module.state.value.restoreRequired) yield()
                fixture.display.available = false
                fixture.module.adjust(1)
                fixture.failed.await()
                assertEquals(listOf(R.string.tally_display_failed), fixture.reported)
                assertEquals(true, fixture.preferences.values["display.restore_time"])
                assertFalse(fixture.module.active)
            } finally {
                scope.cancel()
            }
        }
    }

    private class Fixture(scope: CoroutineScope) {
        val host = MutableStateFlow(LabState(connection = SessionState.READY))
        val display = Display()
        val preferences = Preferences()
        val failed = CompletableDeferred<Unit>()
        val reported = mutableListOf<Int>()
        val environment: ModuleEnvironment = ModuleEnvironment(
            state = host,
            scope = scope,
            busy = { false },
            disconnecting = { false },
            execute = { action, block ->
                if (host.value.activeAction == null || host.value.activeAction == action) {
                    block()
                    true
                } else {
                    false
                }
            },
            changed = { host.value = host.value.copy(activeAction = module.action.takeIf { module.active }) },
            report = {},
            reportResource = { reported += it },
            log = {},
            failConnection = { failed.complete(Unit) },
        )
        val module: TallyCounterModule = TallyCounterModule(environment, display)
        private val session = WatchSession(Transport()) {}

        suspend fun connect() {
            module.bind(session)
            module.load(WatchActionStore(preferences.instance))
            session.connect()
        }
    }

    private class Display : WatchHandDisplay {
        val shown = CompletableDeferred<Unit>()
        val restoring = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        var succeeds = true
        var available = true
        override val mainDialWritable = true

        override suspend fun showMainHands(hands: HandAngles, owner: WatchAction): Boolean {
            if (!available) return false
            shown.complete(Unit)
            return true
        }

        override suspend fun restore(owner: WatchAction, cleanup: Boolean): Boolean {
            restoring.complete(Unit)
            finish.await()
            return succeeds
        }
    }

    private class Transport : WatchTransport {
        override var isConnected = false
        override val deviceInformation = DeviceInformation(null, null)
        private val responses = ArrayDeque(
            listOf(
                MessagePack.encode(mapOf(0 to mapOf(200 to "comp_def", 201 to "remote_data"))),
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

    private class Preferences {
        val values = mutableMapOf<String, Any?>()
        val instance = Proxy.newProxyInstance(
            SharedPreferences::class.java.classLoader,
            arrayOf(SharedPreferences::class.java),
        ) { _, method, arguments ->
            val args = arguments.orEmpty()
            when (method.name) {
                "edit" -> editor()
                "contains" -> values.containsKey(args[0])
                "getString", "getStringSet", "getBoolean", "getInt" -> values[args[0]] ?: args[1]
                else -> error("Unexpected preference read: ${method.name}")
            }
        } as SharedPreferences

        private fun editor(): SharedPreferences.Editor {
            val pending = mutableMapOf<String, Any?>()
            return Proxy.newProxyInstance(
                SharedPreferences.Editor::class.java.classLoader,
                arrayOf(SharedPreferences.Editor::class.java),
            ) { proxy, method, arguments ->
                val args = arguments.orEmpty()
                when (method.name) {
                    "putString", "putStringSet", "putBoolean", "putInt" -> {
                        pending[args[0] as String] = args[1]
                        proxy
                    }

                    "remove" -> {
                        pending[args[0] as String] = null
                        proxy
                    }

                    "apply", "commit" -> {
                        values.putAll(pending)
                        true
                    }

                    else -> error("Unexpected preference write: ${method.name}")
                }
            } as SharedPreferences.Editor
        }
    }
}
