package io.github.jonassjoh.kronaby.android.modules.timing

import android.content.Context
import android.os.SystemClock
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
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
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionRow
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionSwitchRow
import io.github.jonassjoh.kronaby.android.ui.designsystem.NumberStepper
import io.github.jonassjoh.kronaby.core.actions.ActionAssignment
import io.github.jonassjoh.kronaby.core.actions.ModuleTask
import io.github.jonassjoh.kronaby.core.actions.Stopwatch
import io.github.jonassjoh.kronaby.core.actions.StopwatchFeature
import io.github.jonassjoh.kronaby.core.actions.TemporaryDialDuration
import io.github.jonassjoh.kronaby.core.actions.WatchAction
import io.github.jonassjoh.kronaby.core.actions.WatchFeature
import io.github.jonassjoh.kronaby.core.actions.displayTemporaryDial
import io.github.jonassjoh.kronaby.core.actions.durationHands
import io.github.jonassjoh.kronaby.core.connection.WatchSession
import io.github.jonassjoh.kronaby.core.protocol.WatchButtonEvent
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Press = start (one pulse) / stop (two pulses). On stop the main hands show the time for a few seconds:
 * hour hand = minutes, minute hand = seconds. Timing runs on the phone.
 */
class StopwatchModule(
    private val context: Context,
    private val environment: ModuleEnvironment,
    private val dials: DialController,
    override val action: WatchAction = WatchAction.STOPWATCH,
) : WatchModule {
    override val title = R.string.action_stopwatch
    override val description = R.string.action_stopwatch_description
    private var trigger: StopwatchFeature? = null
    override val feature: WatchFeature? get() = trigger
    private var target: WatchSession? = null
    private val stopwatch = Stopwatch()
    private var running by mutableStateOf(false)
    private var lastResult by mutableLongStateOf(0L)
    private var seconds by mutableStateOf(DEFAULT_SHOW_SECONDS)
    private var live by mutableStateOf(false)
    private val display = ModuleTask(environment.scope, environment.changed)

    // While the live display runs, its own write keeps the dial busy for part of every second.
    private var liveShowing = false
    override val working get() = display.active

    override fun load(store: WatchActionStore?) {
        seconds = store?.integer(SECONDS, DEFAULT_SHOW_SECONDS)?.coerceIn(TemporaryDialDuration.range)
            ?: DEFAULT_SHOW_SECONDS
        live = store?.boolean(LIVE, false) ?: false
    }

    override fun bind(session: WatchSession) {
        target = session
        trigger = StopwatchFeature(session, action)
    }

    override fun onEvent(event: WatchButtonEvent, assignment: ActionAssignment?) {
        // The stop press must not be dropped for the live display's own write. Busy for another reason drops it as
        // before.
        val ownWrite = liveShowing && dials.working
        if ((environment.busy() && !ownWrite) || environment.disconnecting() ||
            trigger?.requested(event, assignment) != true
        ) {
            return
        }
        val session = target ?: return
        var result: Long? = null
        var toggled = false
        environment.execute(action) {
            result = stopwatch.toggle(SystemClock.elapsedRealtime())
            toggled = true
        }
        if (!toggled) return
        running = stopwatch.running
        val elapsed = result
        if (elapsed != null) lastResult = elapsed
        environment.scope.launch {
            // Also at a start in live mode: while the result of the run before is on the hands, the live display
            // cannot begin.
            if (elapsed != null || live) display.cleanup()
            sendWatchFeedback(session, if (elapsed == null) 1 else 2, eligible = { target === session }, failed = {})
            if (elapsed != null) {
                show(session, elapsed)
            } else if (live && stopwatch.running) {
                showLive(session)
            }
        }
    }

    /** Live: the hands follow the running time every second until the stopwatch stops. */
    private fun showLive(session: WatchSession) {
        display.start {
            liveShowing = true
            try {
                while (stopwatch.running) {
                    // A stop can now arrive during the write; cancelling a GATT write half way closes the link.
                    val shown = withContext(NonCancellable) {
                        dials.showMainHands(durationHands(stopwatch.elapsed(SystemClock.elapsedRealtime())), action)
                    }
                    if (!shown) break
                    delay(LIVE_STEP_MILLIS)
                }
            } finally {
                liveShowing = false
                withContext(NonCancellable) { if (target === session) dials.restore(action, cleanup = true) }
            }
        }
    }

    private fun show(session: WatchSession, millis: Long) {
        display.start {
            displayTemporaryDial(
                seconds,
                show = {
                    val displayed = dials.showMainHands(durationHands(millis), action)
                    // Kept awake like other temporary results: a sleeping phone would leave the hands standing.
                    if (displayed) dials.keepTemporaryDisplayAwake(action, seconds)
                    displayed
                },
                restore = { if (target === session) dials.restore(action, cleanup = true) },
            )
        }
    }

    override fun deactivate() {
        display.cancel()
    }

    override suspend fun cleanup() {
        display.cleanup()
    }

    override fun onDisconnected() {
        display.cancel()
    }

    @Composable
    override fun Mode() {
        Text(
            if (running) {
                stringResource(R.string.stopwatch_running)
            } else {
                stringResource(R.string.stopwatch_last, formatDuration(lastResult))
            },
        )
        CompanionRow(stringResource(R.string.stopwatch_reset), onClick = {
            stopwatch.reset()
            running = false
            lastResult = 0
        })
    }

    @Composable
    override fun rememberEditor(): ModuleEditor {
        var duration by rememberSaveable { mutableStateOf(seconds) }
        var liveDraft by rememberSaveable { mutableStateOf(live) }
        return object : ModuleEditor {
            override val dirty = duration != seconds || liveDraft != live
            override val valid = duration in TemporaryDialDuration.range
            override val configuration = ModuleConfiguration {
                it.integer(SECONDS, duration)
                it.boolean(LIVE, liveDraft)
            }

            override fun saved() {
                seconds = duration
                live = liveDraft
            }

            @Composable
            override fun Settings(editable: Boolean) {
                CompanionSwitchRow(
                    stringResource(R.string.timing_live),
                    stringResource(R.string.timing_live_description),
                    liveDraft,
                    editable,
                ) { liveDraft = it }
                NumberStepper(stringResource(R.string.timing_show_seconds), duration, SHOW_RANGE, editable) {
                    duration = it
                }
                Text(stringResource(R.string.timing_hands_guide))
            }
        }
    }

    private companion object {
        const val SECONDS = "stopwatch.show_seconds"
        const val LIVE = "stopwatch.live"
        const val LIVE_STEP_MILLIS = 1_000L
        const val DEFAULT_SHOW_SECONDS = 8
        val SHOW_RANGE = 3..60
    }
}

internal fun formatDuration(millis: Long): String {
    val total = millis / 1000
    return if (total >= 3600) {
        "%d:%02d:%02d".format(total / 3600, total / 60 % 60, total % 60)
    } else {
        "%d:%02d".format(total / 60, total % 60)
    }
}
