package io.github.jonassjoh.kronaby.android.dial

import io.github.jonassjoh.kronaby.core.dial.DialAccess
import io.github.jonassjoh.kronaby.core.dial.DialCapabilities
import io.github.jonassjoh.kronaby.core.dial.DialConfiguration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DialStateTest {
    private fun state(access: DialAccess, faceCount: Int) =
        DialState(DialConfiguration(access = access), DialCapabilities(faceCount = faceCount))

    @Test
    fun anUnknownFaceCountLeavesTheMainDialToTheLockAlone() {
        // `cap` missing or unreadable: main hands only need the commands, as before the lock existed.
        assertEquals(listOf(3, 1, 0), DialAccess.entries.map { state(it, faceCount = 0).writableFaces })
        assertFalse(state(DialAccess.ALL, faceCount = 0).dialLocked(0))
        assertFalse(state(DialAccess.MAIN, faceCount = 0).dialLocked(0))
        assertTrue(state(DialAccess.MAIN, faceCount = 0).dialLocked(1))
        assertTrue(state(DialAccess.NONE, faceCount = 0).dialLocked(0))
    }

    @Test
    fun aReportedFaceCountStillLimitsTheWritableFaces() {
        assertEquals(listOf(2, 1, 0), DialAccess.entries.map { state(it, faceCount = 2).writableFaces })
        assertEquals(1, state(DialAccess.ALL, faceCount = 1).writableFaces)
        assertTrue(state(DialAccess.ALL, faceCount = 2).dialLocked(2))
        assertFalse(state(DialAccess.ALL, faceCount = 2).dialLocked(1))
    }
}
