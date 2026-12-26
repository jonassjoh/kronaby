package io.github.jonassjoh.kronaby.core

import io.github.jonassjoh.kronaby.core.actions.ActionAssignment
import io.github.jonassjoh.kronaby.core.actions.ActionTrigger
import io.github.jonassjoh.kronaby.core.actions.ModuleEnablement
import io.github.jonassjoh.kronaby.core.actions.WatchAction
import io.github.jonassjoh.kronaby.core.actions.assignmentConflict
import io.github.jonassjoh.kronaby.core.actions.updateActionAssignment
import io.github.jonassjoh.kronaby.core.protocol.WatchButton
import io.github.jonassjoh.kronaby.core.protocol.WatchGesture
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ModuleEnablementTest {
    private val action = WatchAction.TALLY_COUNTER
    private val first = ActionTrigger(WatchButton.TOP, WatchGesture.PRESS)
    private val second = ActionTrigger(WatchButton.BOTTOM, WatchGesture.DOUBLE_PRESS)
    private val assignments = listOf(first, second).map { ActionAssignment(it, action) }

    @Test
    fun existingModulesDefaultEnabledAndCanBeReenabledWithoutDeletingAssignments() {
        val initial = ModuleEnablement()
        assertTrue(initial.isEnabled(action))
        val disabled = initial.withEnabled(action, false)
        assertFalse(disabled.isEnabled(action))
        assertEquals(initial, disabled.withEnabled(action, true))
    }

    @Test
    fun unassigningOneTriggerKeepsTheOtherAndRequiresNoReplacement() {
        assertEquals(listOf(assignments[1]), updateActionAssignment(assignments, action, first, null))
        assertEquals(emptyList(), updateActionAssignment(listOf(assignments[0]), action, first, null))
        assertEquals(assignments, updateActionAssignment(assignments, action, null, null))
    }

    @Test
    fun movingCannotOverwriteAnExistingGestureAndReassignmentAfterUnassignIsAllowed() {
        assertFailsWith<IllegalArgumentException> { updateActionAssignment(assignments, action, first, second) }
        val unassigned = updateActionAssignment(assignments, action, first, null)
        assertEquals(assignments.toSet(), updateActionAssignment(unassigned, action, null, first).toSet())
    }

    @Test
    fun aGestureThatWentToAnotherActionConflictsEvenWhenItWasThisActionsOwn() {
        // A profile switch under an open action page: the page still names `first`, which another action has now.
        val switched = listOf(ActionAssignment(first, WatchAction.DICE))
        assertTrue(assignmentConflict(switched, action, first, first))
        assertFailsWith<IllegalArgumentException> { updateActionAssignment(switched, action, first, first) }
        assertFalse(assignmentConflict(assignments, action, first, first))
        assertTrue(assignmentConflict(assignments, action, first, second))
        assertFalse(assignmentConflict(switched, action, first, null))
    }

    @Test
    fun theConflictCheckCoversEveryCaseTheUpdateRefuses() {
        val triggers = listOf(first, second, null)
        val layouts = listOf(
            emptyList(),
            assignments,
            listOf(ActionAssignment(first, WatchAction.DICE)),
            listOf(ActionAssignment(first, WatchAction.DICE), ActionAssignment(second, action)),
        )
        for (layout in layouts) {
            for (previous in triggers) {
                for (next in triggers) {
                    val refused = runCatching { updateActionAssignment(layout, action, previous, next) }.isFailure
                    assertEquals(refused, assignmentConflict(layout, action, previous, next))
                }
            }
        }
    }
}
