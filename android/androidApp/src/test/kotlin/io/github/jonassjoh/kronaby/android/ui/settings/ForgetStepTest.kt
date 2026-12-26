package io.github.jonassjoh.kronaby.android.ui.settings

import io.github.jonassjoh.kronaby.core.connection.SessionState
import kotlin.test.Test
import kotlin.test.assertEquals

class ForgetStepTest {
    @Test
    fun anIdleLinkForgetsAtOnce() {
        assertEquals(ForgetStep.NOW, forgetStep(selected = true, SessionState.DISCONNECTED, busy = false))
        assertEquals(ForgetStep.NOW, forgetStep(selected = false, SessionState.DISCONNECTED, busy = false))
    }

    @Test
    fun theWatchThatHoldsTheLinkIsDisconnectedFirst() {
        for (connection in SessionState.entries - SessionState.DISCONNECTED) {
            assertEquals(ForgetStep.AFTER_DISCONNECT, forgetStep(selected = true, connection, busy = false))
        }
        assertEquals(ForgetStep.AFTER_DISCONNECT, forgetStep(selected = true, SessionState.DISCONNECTED, busy = true))
    }

    @Test
    fun anotherWatchIsNeverDisconnectedForIt() {
        // This used to wait without a word and forget the watch whenever the link dropped later.
        for (connection in SessionState.entries - SessionState.DISCONNECTED) {
            for (busy in listOf(false, true)) {
                assertEquals(ForgetStep.OTHER_WATCH_CONNECTED, forgetStep(selected = false, connection, busy))
            }
        }
        assertEquals(ForgetStep.BUSY, forgetStep(selected = false, SessionState.DISCONNECTED, busy = true))
    }
}
