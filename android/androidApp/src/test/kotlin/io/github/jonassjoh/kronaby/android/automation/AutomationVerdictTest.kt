package io.github.jonassjoh.kronaby.android.automation

import io.github.jonassjoh.kronaby.core.automation.AutomationKind
import io.github.jonassjoh.kronaby.core.automation.AutomationRequest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AutomationVerdictTest {
    private val token = "0123456789abcdef"

    private fun verdict(enabled: Boolean = true, extra: (String) -> String?) =
        AutomationVerdict.of(AutomationKind.VIBRATE, enabled, { it == token }, extra)

    @Test
    fun whileAutomationIsOffNoExtraIsRead() {
        assertEquals(AutomationVerdict.Off, verdict(enabled = false) { error("An extra was read") })
    }

    @Test
    fun aTokenThatCannotBeReadIsAWrongToken() {
        assertEquals(AutomationVerdict.WrongToken, verdict { throw IllegalStateException("Unknown class") })
        assertEquals(AutomationVerdict.WrongToken, verdict { throw StackOverflowError() })
    }

    @Test
    fun aWrongOrMissingTokenLeavesTheOtherExtrasUnread() {
        val extras = mapOf("token" to "something else")
        fun read(name: String): String? = if (name == "token") extras[name] else error("An extra was read")

        assertEquals(AutomationVerdict.WrongToken, verdict(extra = ::read))
        assertEquals(AutomationVerdict.WrongToken, verdict { name -> if (name == "token") null else error(name) })
    }

    @Test
    fun anExtraThatCannotBeReadMakesTheCommandInvalid() {
        fun unreadable(name: String): String? = if (name == "token") token else throw IllegalStateException(name)
        fun tooDeep(name: String): String? = if (name == "token") token else throw StackOverflowError()

        assertEquals(AutomationVerdict.InvalidExtras, verdict(extra = ::unreadable))
        assertEquals(AutomationVerdict.InvalidExtras, verdict(extra = ::tooDeep))
        assertEquals(AutomationVerdict.InvalidExtras, verdict { name -> if (name == "token") token else "ten" })
    }

    @Test
    fun theTokenAndValidExtrasGiveTheRequest() {
        val extras = mapOf("token" to token, "pulses" to "3")
        assertEquals(AutomationVerdict.Accepted(AutomationRequest.Vibrate(3)), verdict(extra = extras::get))
    }

    @Test
    fun rejectionsAreLoggedOncePerWindowWithTheNumberLeftOut() {
        var elapsedMillis = 5_000L
        val rejections = AutomationRejectionLog { elapsedMillis }

        assertEquals("rejected", rejections.line("rejected"))
        repeat(3) {
            elapsedMillis += 1_000
            assertNull(rejections.line("rejected"))
        }
        elapsedMillis += AutomationRejectionLog.WINDOW_MILLIS
        assertEquals("rejected (3 more not logged)", rejections.line("rejected"))
        elapsedMillis += AutomationRejectionLog.WINDOW_MILLIS
        assertEquals("rejected", rejections.line("rejected"))
    }
}
