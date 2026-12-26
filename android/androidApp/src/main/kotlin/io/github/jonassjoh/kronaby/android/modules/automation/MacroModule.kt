package io.github.jonassjoh.kronaby.android.modules.automation

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import io.github.jonassjoh.kronaby.android.R
import io.github.jonassjoh.kronaby.android.modules.ModuleEditor
import io.github.jonassjoh.kronaby.android.modules.ModuleEnvironment
import io.github.jonassjoh.kronaby.android.modules.WatchModule
import io.github.jonassjoh.kronaby.android.persistence.ModuleConfiguration
import io.github.jonassjoh.kronaby.android.persistence.WatchActionStore
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionIcon
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionRow
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionSymbol
import io.github.jonassjoh.kronaby.android.ui.designsystem.NumberStepper
import io.github.jonassjoh.kronaby.core.actions.ActionAssignment
import io.github.jonassjoh.kronaby.core.actions.ButtonActionFeature
import io.github.jonassjoh.kronaby.core.actions.WatchAction
import io.github.jonassjoh.kronaby.core.actions.WatchFeature
import io.github.jonassjoh.kronaby.core.connection.WatchSession
import io.github.jonassjoh.kronaby.core.protocol.WatchButtonEvent
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** One gesture runs several actions in a row, with a pause between them. No Tasker needed. */
class MacroModule(private val environment: ModuleEnvironment, override val action: WatchAction = WatchAction.MACRO) :
    WatchModule {
    override val title = R.string.action_macro
    override val description = R.string.action_macro_description
    private var trigger: ButtonActionFeature? = null
    override val feature: WatchFeature? get() = trigger
    private var steps by mutableStateOf(emptyList<WatchAction>())
    private var pause by mutableStateOf(DEFAULT_PAUSE)
    private var job: Job? = null
    override val references: Set<WatchAction> get() = steps.toSet()

    override fun load(store: WatchActionStore?) {
        steps = decode(store?.string(STEPS).orEmpty())
        pause = store?.integer(PAUSE, DEFAULT_PAUSE)?.coerceIn(PAUSES) ?: DEFAULT_PAUSE
    }

    override fun bind(session: WatchSession) {
        trigger = ButtonActionFeature(session, action)
    }

    override fun onEvent(event: WatchButtonEvent, assignment: ActionAssignment?) {
        if (environment.disconnecting() || trigger?.requested(event, assignment) != true) return
        if (job?.isActive == true || steps.isEmpty()) return
        var accepted = false
        environment.execute(action) { accepted = true }
        if (!accepted) return
        job = environment.scope.launch {
            steps.forEachIndexed { index, step ->
                if (index > 0) {
                    delay(pause * MILLIS_PER_SECOND)
                    // Most actions drop a press while the watch is busy, as it is with the hands or pulses of the
                    // step before. The step is run in any case, as before; the module decides.
                    if (!idleInTime()) environment.log("Macro step ${step.name}: watch still busy")
                }
                if (!environment.runAction(step)) environment.log("Macro step ${step.name} skipped")
            }
        }
    }

    private suspend fun idleInTime(): Boolean = withTimeoutOrNull(BUSY_WAIT_MILLIS) {
        while (environment.busy()) delay(BUSY_POLL_MILLIS)
    } != null

    override fun deactivate() {
        job?.cancel()
    }

    @Composable
    override fun rememberEditor(): ModuleEditor {
        var stepsText by rememberSaveable { mutableStateOf(encode(steps)) }
        var pauseDraft by rememberSaveable { mutableStateOf(pause) }
        val draft = decode(stepsText)
        return object : ModuleEditor {
            override val dirty = draft != steps || pauseDraft != pause
            override val valid = draft.isNotEmpty()
            override val validationError = R.string.macro_empty
            override val configuration = ModuleConfiguration {
                it.string(STEPS, stepsText)
                it.integer(PAUSE, pauseDraft)
            }

            override fun saved() {
                steps = draft
                pause = pauseDraft
            }

            @Composable
            override fun Settings(editable: Boolean) {
                Text(stringResource(R.string.macro_steps))
                draft.forEachIndexed { index, step ->
                    CompanionRow(
                        "${index + 1}. ${environment.describeAction(step)}",
                        enabled = editable,
                        onClick = { stepsText = encode(draft.filterIndexed { i, _ -> i != index }) },
                        trailing = { CompanionIcon(CompanionSymbol.CLOSE) },
                    )
                }
                Text(stringResource(R.string.macro_add))
                environment.macroChoices().forEach { choice ->
                    CompanionRow(
                        environment.describeAction(choice),
                        enabled = editable && draft.size < MAX_STEPS,
                        onClick = { stepsText = encode(draft + choice) },
                        trailing = { CompanionIcon(CompanionSymbol.PLUS) },
                    )
                }
                NumberStepper(stringResource(R.string.macro_pause), pauseDraft, PAUSES, editable) { pauseDraft = it }
                Text(stringResource(R.string.macro_guide))
            }
        }
    }

    private fun encode(list: List<WatchAction>) = list.joinToString(",") { it.name }

    private fun decode(text: String): List<WatchAction> = text.split(',').filter { it.isNotBlank() }
        .mapNotNull { runCatching { WatchAction.valueOf(it) }.getOrNull() }.filter { it.base != WatchAction.MACRO }

    private companion object {
        const val STEPS = "macro.steps"
        const val PAUSE = "macro.pause"
        const val DEFAULT_PAUSE = 1
        val PAUSES = 0..10
        const val MAX_STEPS = 10
        const val MILLIS_PER_SECOND = 1000L
        const val BUSY_WAIT_MILLIS = 10_000L
        const val BUSY_POLL_MILLIS = 100L
    }
}
