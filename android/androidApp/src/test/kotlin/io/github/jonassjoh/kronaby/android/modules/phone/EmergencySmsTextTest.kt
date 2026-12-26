package io.github.jonassjoh.kronaby.android.modules.phone

import io.github.jonassjoh.kronaby.core.actions.SavedPlace
import kotlin.test.Test
import kotlin.test.assertEquals

class EmergencySmsTextTest {
    private val link = "https://maps.google.com/?q=59.334591,18.063240"
    private val fix = EmergencyPosition(59.334591, 18.06324, fixedAt = 1_000)
    private val lastKnown = { fixedAt: Long -> "(last known, $fixedAt)" }

    private fun text(message: String, position: EmergencyPosition?) =
        emergencySmsText(message, position, lastKnown, "(unknown)")

    @Test
    fun aFixTakenForTheMessageOrARecentCachedOneIsSentAsThePosition() {
        assertEquals("Help $link", text("Help", fix))
        assertEquals("Help $link", text("Help", fix.copy(ageMillis = SavedPlace.MAX_FIX_AGE_MILLIS)))
    }

    @Test
    fun anOldCachedPositionIsMarkedWithItsTimeAndNeverReadsAsCurrent() {
        val hoursOld = fix.copy(ageMillis = 3 * 60 * 60 * 1_000L)
        assertEquals("Help (last known, 1000) $link", text("Help", hoursOld))
        assertEquals(
            "Help (last known, 1000) $link",
            text("Help", fix.copy(ageMillis = SavedPlace.MAX_FIX_AGE_MILLIS + 1)),
        )
        // A fix dated after now cannot be trusted either.
        assertEquals("Help (last known, 1000) $link", text("Help", fix.copy(ageMillis = -1)))
    }

    @Test
    fun withoutAPositionTheTextSaysSoInsteadOfEndingInAnEmptyLabel() {
        assertEquals("Emergency! My position: (unknown)", text("Emergency! My position:", null))
    }
}
