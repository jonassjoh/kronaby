package io.github.jonassjoh.kronaby.core.actions

/** Per-watch module choices, independent of assignments and supported commands. */
data class ModuleEnablement(val disabled: Set<WatchAction> = emptySet()) {
    fun isEnabled(action: WatchAction): Boolean = action !in disabled

    fun withEnabled(action: WatchAction, enabled: Boolean): ModuleEnablement =
        copy(disabled = if (enabled) disabled - action else disabled + action)
}

/**
 * True when [next] is taken: by another action, or by [action] itself on a trigger other than the [previous] one being
 * edited. The one check for every caller of [updateActionAssignment], so that none can reach its `require`.
 */
fun assignmentConflict(
    current: List<ActionAssignment>,
    action: WatchAction,
    previous: ActionTrigger?,
    next: ActionTrigger?,
): Boolean = next != null && current.any { it.trigger == next && !(it.trigger == previous && it.action == action) }

fun updateActionAssignment(
    current: List<ActionAssignment>,
    action: WatchAction,
    previous: ActionTrigger?,
    next: ActionTrigger?,
): List<ActionAssignment> {
    require(!assignmentConflict(current, action, previous, next)) { "The requested trigger already has an assignment" }
    val retained = current.filterNot { it.action == action && it.trigger == previous }
    return if (next == null) retained else retained + ActionAssignment(next, action)
}
