package io.github.jonassjoh.kronaby.android.ui.actions

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.github.jonassjoh.kronaby.android.R
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionRow
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionSection
import io.github.jonassjoh.kronaby.android.ui.designsystem.GestureMark
import io.github.jonassjoh.kronaby.android.ui.diagnostics.buttonLabel
import io.github.jonassjoh.kronaby.core.actions.TallyCounter
import io.github.jonassjoh.kronaby.core.actions.TallyOperation
import kotlin.math.abs

@Composable
internal fun TallyControlGuide() {
    TallyCounter.controls.groupBy { it.button }.forEach { (button, controls) ->
        CompanionSection(stringResource(R.string.pusher_name, buttonLabel(button))) {
            controls.forEach { control ->
                val description = when (control.operation) {
                    TallyOperation.ADJUST -> stringResource(
                        if (control.delta > 0) R.string.counter_increment_by else R.string.counter_decrement_by,
                        abs(control.delta),
                    )

                    TallyOperation.RESET -> stringResource(R.string.tally_reset)

                    TallyOperation.EXIT -> stringResource(R.string.stop_counter)
                }
                CompanionRow(description, trailing = { GestureMark(control.gesture) })
            }
        }
    }
}
