package io.github.jonassjoh.kronaby.core.actions

import io.github.jonassjoh.kronaby.core.connection.WatchCommandClient
import io.github.jonassjoh.kronaby.core.protocol.WatchButtonEvent
import io.github.jonassjoh.kronaby.core.protocol.WatchCommand

data class FeatureAvailability(val missingCommands: Set<WatchCommand>) {
    val available: Boolean get() = missingCommands.isEmpty()
}

interface WatchFeature {
    val action: WatchAction

    fun availability(): FeatureAvailability

    /** Whether this feature, while it is the active mode, uses [event] itself; then not even Emergency gets it. */
    fun claims(event: WatchButtonEvent): Boolean = false

    fun onDisconnected() {}
}

/** Common command requirements and binding matching; lifecycle/state remain feature-specific. */
abstract class CommandWatchFeature(
    protected val watch: WatchCommandClient,
    private val requiredCommands: Set<WatchCommand>,
) : WatchFeature {
    final override fun availability(): FeatureAvailability =
        FeatureAvailability(requiredCommands.filterNot(watch::hasCommand).toSet())

    protected fun matches(event: WatchButtonEvent, assignment: ActionAssignment?): Boolean =
        assignment?.action == action && assignment.trigger.matches(event)
}

/** Exact one-shot trigger policy; platform effects and additional command requirements are injected. */
open class ButtonActionFeature(
    watch: WatchCommandClient,
    final override val action: WatchAction,
    requiredCommands: Set<WatchCommand> = setOf(WatchCommand.BUTTON),
) : CommandWatchFeature(watch, requiredCommands) {
    fun requested(event: WatchButtonEvent, assignment: ActionAssignment?): Boolean =
        availability().available && matches(event, assignment)

    protected fun perform(event: WatchButtonEvent, assignment: ActionAssignment?, effect: () -> Unit) {
        if (requested(event, assignment)) effect()
    }
}
