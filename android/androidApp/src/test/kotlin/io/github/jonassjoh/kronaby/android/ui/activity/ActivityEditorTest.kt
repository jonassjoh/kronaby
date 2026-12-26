package io.github.jonassjoh.kronaby.android.ui.activity

import io.github.jonassjoh.kronaby.core.activity.StepGoal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ActivityEditorTest {
    @Test
    fun typingAGoalNeverRewritesTheField() {
        // Every prefix of 12000 used to snap to a valid goal and replace what was typed.
        for (prefix in listOf("1", "12", "120", "1200", "12000")) {
            assertEquals(prefix, typedGoalText(prefix))
        }
        assertEquals("12000", typedGoalText("12 000 steps"))
        assertEquals("99999", typedGoalText("999999"))
        assertEquals("", typedGoalText(""))
    }

    @Test
    fun onlyAnotherTypedNumberWaitsForSave() {
        assertNull(pendingTypedGoal("", goal = 10_000))
        assertNull(pendingTypedGoal("10000", goal = 10_000))
        assertEquals(12_000, pendingTypedGoal("12000", goal = 10_000))
        assertEquals(1, pendingTypedGoal("1", goal = 10_000))
    }

    @Test
    fun saveRefusesATypedNumberThatIsNoGoal() {
        val refused = listOf("1", "499", "12345", "30500", "99999").map { pendingTypedGoal(it, goal = 10_000) }
        refused.forEach { typed -> assertFalse(StepGoal.valid(checkNotNull(typed))) }
        assertTrue(StepGoal.valid(checkNotNull(pendingTypedGoal("12000", goal = 10_000))))
        assertTrue(StepGoal.valid(checkNotNull(pendingTypedGoal("500", goal = 10_000))))
    }
}
