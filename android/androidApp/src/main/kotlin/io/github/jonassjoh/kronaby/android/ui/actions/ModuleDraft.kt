package io.github.jonassjoh.kronaby.android.ui.actions

import androidx.compose.runtime.saveable.listSaver
import io.github.jonassjoh.kronaby.core.actions.ActionAssignment
import io.github.jonassjoh.kronaby.core.actions.ActionTrigger
import io.github.jonassjoh.kronaby.core.actions.WatchAction
import io.github.jonassjoh.kronaby.core.actions.assignmentConflict
import io.github.jonassjoh.kronaby.core.protocol.WatchButton
import io.github.jonassjoh.kronaby.core.protocol.WatchGesture

/**
 * [profile]: the profile to save into when it is not the one the pusher uses now (null = that one).
 * [mirror]: the action is on the same gesture in every profile.
 */
internal data class ModuleDraft(
    val button: WatchButton?,
    val gesture: WatchGesture,
    val enabled: Boolean = true,
    val profile: String? = null,
    val mirror: Boolean = false,
) {
    val trigger get() = button?.let { ActionTrigger(it, gesture) }

    fun isDirty(previous: ActionTrigger?, savedEnabled: Boolean = true, savedMirror: Boolean = false): Boolean =
        trigger != previous || enabled != savedEnabled || profile != null || mirror != savedMirror

    fun conflicts(assignments: List<ActionAssignment>, action: WatchAction, previous: ActionTrigger?): Boolean =
        assignmentConflict(assignments, action, previous, trigger)
}

internal val ModuleDraftSaver = listSaver<ModuleDraft, Any>(
    save = { listOf(it.button?.name.orEmpty(), it.gesture.name, it.enabled, it.profile.orEmpty(), it.mirror) },
    restore = {
        ModuleDraft(
            (it[0] as String).takeIf(String::isNotEmpty)?.let(WatchButton::valueOf),
            WatchGesture.valueOf(it[1] as String),
            it[2] as Boolean,
            (it.getOrNull(3) as? String)?.takeIf(String::isNotEmpty),
            it.getOrNull(4) as? Boolean ?: false,
        )
    },
)
