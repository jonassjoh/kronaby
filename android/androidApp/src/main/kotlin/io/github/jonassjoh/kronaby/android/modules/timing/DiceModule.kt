package io.github.jonassjoh.kronaby.android.modules.timing

import android.content.Context
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import io.github.jonassjoh.kronaby.android.R
import io.github.jonassjoh.kronaby.android.dial.DialController
import io.github.jonassjoh.kronaby.android.modules.ModuleEditor
import io.github.jonassjoh.kronaby.android.modules.ModuleEnvironment
import io.github.jonassjoh.kronaby.android.modules.WatchModule
import io.github.jonassjoh.kronaby.android.modules.feedback.sendWatchFeedback
import io.github.jonassjoh.kronaby.android.persistence.ModuleConfiguration
import io.github.jonassjoh.kronaby.android.persistence.WatchActionStore
import io.github.jonassjoh.kronaby.android.ui.dial.DialChoice
import io.github.jonassjoh.kronaby.core.actions.ActionAssignment
import io.github.jonassjoh.kronaby.core.actions.Dice
import io.github.jonassjoh.kronaby.core.actions.DiceFeature
import io.github.jonassjoh.kronaby.core.actions.ModuleTask
import io.github.jonassjoh.kronaby.core.actions.WatchAction
import io.github.jonassjoh.kronaby.core.actions.WatchFeature
import io.github.jonassjoh.kronaby.core.actions.displayTemporaryDial
import io.github.jonassjoh.kronaby.core.connection.WatchSession
import io.github.jonassjoh.kronaby.core.protocol.WatchButtonEvent
import kotlinx.coroutines.launch
import kotlin.random.Random

/** Roll a die with a press; the result is shown on the main hands for a few seconds. */
class DiceModule(
    private val context: Context,
    private val environment: ModuleEnvironment,
    private val dials: DialController,
    override val action: WatchAction = WatchAction.DICE,
) : WatchModule {
    override val title = R.string.action_dice
    override val description = R.string.action_dice_description
    private var trigger: DiceFeature? = null
    override val feature: WatchFeature? get() = trigger
    private var target: WatchSession? = null
    private var sides by mutableStateOf(Dice.DEFAULT_SIDES)
    private var last by mutableStateOf<Int?>(null)
    private val display = ModuleTask(environment.scope, environment.changed)
    override val working get() = display.active

    override fun load(store: WatchActionStore?) {
        sides = store?.integer(SIDES, Dice.DEFAULT_SIDES)?.takeIf { it in Dice.SIDES } ?: Dice.DEFAULT_SIDES
    }

    override fun bind(session: WatchSession) {
        target = session
        trigger = DiceFeature(session, action)
    }

    override fun onEvent(event: WatchButtonEvent, assignment: ActionAssignment?) {
        if (display.active || environment.busy() || environment.disconnecting() ||
            trigger?.requested(event, assignment) != true
        ) {
            return
        }
        val session = target ?: return
        var accepted = false
        environment.execute(action) { accepted = true }
        if (!accepted) return
        val result = Random.nextInt(1, sides + 1)
        last = result
        environment.scope.launch { sendWatchFeedback(session, 1, eligible = { target === session }, failed = {}) }
        display.start {
            displayTemporaryDial(
                SHOW_SECONDS,
                show = {
                    val displayed = dials.showMainHands(Dice.hands(result, sides), action)
                    // Kept awake like other temporary results: a sleeping phone would leave the hands standing.
                    if (displayed) dials.keepTemporaryDisplayAwake(action, SHOW_SECONDS)
                    displayed
                },
                restore = { if (target === session) dials.restore(action, cleanup = true) },
            )
        }
    }

    override fun deactivate() = display.cancel()

    override suspend fun cleanup() = display.cleanup()

    override fun onDisconnected() = display.cancel()

    @Composable
    override fun Mode() {
        last?.let { Text(stringResource(R.string.dice_last, it)) }
    }

    @Composable
    override fun rememberEditor(): ModuleEditor {
        var choice by rememberSaveable { mutableStateOf(sides) }
        return object : ModuleEditor {
            override val dirty = choice != sides
            override val configuration = ModuleConfiguration { it.integer(SIDES, choice) }

            override fun saved() {
                sides = choice
            }

            @Composable
            override fun Settings(editable: Boolean) {
                val prefix = stringResource(R.string.dice_prefix)
                DialChoice(stringResource(R.string.dice_sides), choice, Dice.SIDES, { "$prefix$it" }, editable, {
                    choice = it
                })
                Text(stringResource(R.string.dice_guide))
                last?.let { Text(stringResource(R.string.dice_last, it)) }
            }
        }
    }

    private companion object {
        const val SIDES = "dice.sides"
        const val SHOW_SECONDS = 8
    }
}
