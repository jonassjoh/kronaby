package io.github.jonassjoh.kronaby.android.modules.phone

import io.github.jonassjoh.kronaby.core.connection.WatchCommandClient
import io.github.jonassjoh.kronaby.core.protocol.WatchCommand
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class EmergencyConfirmationTest {
    private class Watch : WatchCommandClient {
        val sent = mutableListOf<WatchCommand>()
        override fun hasCommand(command: WatchCommand) = true
        override suspend fun send(command: WatchCommand, encode: (Int) -> ByteArray) {
            sent += command
        }
    }

    private val watch = Watch()
    private var busy = false
    private var connected = true

    private suspend fun confirm() = confirmEmergency(watch, { busy }, { connected })

    @Test
    fun aFreeWatchPulsesAtOnceAndABusyOneWhenItIsFree() = runTest {
        launch { confirm() }
        runCurrent()
        assertEquals(1, watch.sent.size)
        advanceUntilIdle()

        busy = true
        launch { confirm() }
        advanceTimeBy(3_000)
        assertEquals(1, watch.sent.size)
        busy = false
        advanceTimeBy(500)
        assertEquals(List(2) { WatchCommand.VIBRATOR_START }, watch.sent)
    }

    @Test
    fun aWatchThatStaysBusyStillPulsesInTheEnd() = runTest {
        busy = true
        launch { confirm() }
        advanceTimeBy(9_000)
        assertEquals(0, watch.sent.size)
        advanceUntilIdle()
        assertEquals(1, watch.sent.size)
    }

    @Test
    fun aWatchThatIsGoneGetsNothing() = runTest {
        busy = true
        launch { confirm() }
        advanceTimeBy(1_000)
        connected = false
        advanceUntilIdle()
        assertEquals(0, watch.sent.size)
    }
}
