package io.github.jonassjoh.kronaby.android.modules.timing

import android.content.Context
import android.os.SystemClock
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
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionRow
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionSwitchRow
import io.github.jonassjoh.kronaby.android.ui.designsystem.NumberStepper
import io.github.jonassjoh.kronaby.android.ui.dial.DialChoice
import io.github.jonassjoh.kronaby.core.actions.ActionAssignment
import io.github.jonassjoh.kronaby.core.actions.Countdown
import io.github.jonassjoh.kronaby.core.actions.ModuleTask
import io.github.jonassjoh.kronaby.core.actions.TemporaryDialDuration
import io.github.jonassjoh.kronaby.core.actions.TimerDuration
import io.github.jonassjoh.kronaby.core.actions.TimerFeature
import io.github.jonassjoh.kronaby.core.actions.TimerPressAction
import io.github.jonassjoh.kronaby.core.actions.WatchAction
import io.github.jonassjoh.kronaby.core.actions.WatchFeature
import io.github.jonassjoh.kronaby.core.actions.displayTemporaryDial
import io.github.jonassjoh.kronaby.core.actions.durationHands
import io.github.jonassjoh.kronaby.core.connection.WatchSession
import io.github.jonassjoh.kronaby.core.protocol.WatchButtonEvent
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Press = start (one pulse). While running, a press shows the remaining time on the hands or cancels (two pulses),
 * as configured. When the time is up the watch vibrates three times in a row. Timing runs on the phone.
 */
class TimerModule(
    private val context: Context,
    private val environment: ModuleEnvironment,
    private val dials: DialController,
    override val action: WatchAction = WatchAction.TIMER,
) : WatchModule {
    override val title = R.string.action_timer
    override val description = R.string.action_timer_description
    private var trigger: TimerFeature? = null
    override val feature: WatchFeature? get() = trigger
    private var target: WatchSession? = null
    private val countdown = Countdown()
    private var countdownJob: Job? = null
    private var running by mutableStateOf(false)
    private var minutes by mutableStateOf(TimerDuration.DEFAULT_MINUTES)
    private var seconds by mutableStateOf(DEFAULT_SHOW_SECONDS)
    private var pressAction by mutableStateOf(TimerPressAction.SHOW_REMAINING)
    private var live by mutableStateOf(false)
    private val display = ModuleTask(environment.scope, environment.changed)
    override val working get() = display.active

    override fun load(store: WatchActionStore?) {
        minutes = store?.integer(MINUTES, TimerDuration.DEFAULT_MINUTES)?.coerceIn(TimerDuration.minutes)
            ?: TimerDuration.DEFAULT_MINUTES
        seconds = store?.integer(SECONDS, DEFAULT_SHOW_SECONDS)?.coerceIn(SHOW_RANGE) ?: DEFAULT_SHOW_SECONDS
        pressAction = store?.string(PRESS)?.let { name -> TimerPressAction.entries.firstOrNull { it.name == name } }
            ?: TimerPressAction.SHOW_REMAINING
        live = store?.boolean(LIVE, false) ?: false
    }

    override fun bind(session: WatchSession) {
        target = session
        trigger = TimerFeature(session, action)
    }

    override fun onEvent(event: WatchButtonEvent, assignment: ActionAssignment?) {
        if (environment.busy() || environment.disconnecting() || trigger?.requested(event, assignment) != true) return
        val session = target ?: return
        var accepted = false
        environment.execute(action) { accepted = true }
        if (!accepted) return
        val now = SystemClock.elapsedRealtime()
        if (!countdown.running) {
            start(now)
            pulse(session, 1)
            if (live) showLive(session)
            return
        }
        if (live && display.active) {
            // With the live display a press always cancels: the remaining time is already on the hands.
            cancelTimer()
            pulse(session, 2)
            return
        }
        when (pressAction) {
            TimerPressAction.SHOW_REMAINING -> countdown.remaining(now)?.let { show(session, it) }

            TimerPressAction.CANCEL -> {
                cancelTimer()
                pulse(session, 2)
            }
        }
    }

    private fun start(now: Long) {
        val duration = minutes * MILLIS_PER_MINUTE
        countdown.start(now, duration)
        running = true
        countdownJob?.cancel()
        countdownJob = environment.scope.launch {
            delay(duration)
            countdown.cancel()
            running = false
            display.cleanup()
            val session = target
            if (session == null || environment.disconnecting()) {
                environment.report(context.getString(R.string.timer_done_disconnected))
                return@launch
            }
            repeat(ALARM_REPEATS) {
                sendWatchFeedback(session, ALARM_PULSES, eligible = { target === session }, failed = {})
                delay(ALARM_GAP_MILLIS)
            }
        }
    }

    private fun cancelTimer() {
        countdownJob?.cancel()
        countdown.cancel()
        running = false
        display.cancel()
    }

    /** Live: the hands count down every second until the timer ends or is cancelled. */
    private fun showLive(session: WatchSession) {
        display.start {
            try {
                while (countdown.running) {
                    val remaining = countdown.remaining(SystemClock.elapsedRealtime()) ?: break
                    if (!dials.showMainHands(durationHands(remaining), action)) break
                    delay(LIVE_STEP_MILLIS)
                }
            } finally {
                withContext(NonCancellable) { if (target === session) dials.restore(action, cleanup = true) }
            }
        }
    }

    private fun pulse(session: WatchSession, count: Int) {
        environment.scope.launch { sendWatchFeedback(session, count, eligible = { target === session }, failed = {}) }
    }

    private fun show(session: WatchSession, millis: Long) {
        display.start {
            displayTemporaryDial(
                seconds,
                show = { dials.showMainHands(durationHands(millis), action) },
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
        if (running) {
            val remaining = countdown.remaining(SystemClock.elapsedRealtime()) ?: 0
            Text(stringResource(R.string.timer_running, formatDuration(remaining)))
            CompanionRow(stringResource(R.string.timer_cancel), onClick = ::cancelTimer)
        } else {
            Text(stringResource(R.string.timer_idle))
        }
    }

    @Composable
    override fun rememberEditor(): ModuleEditor {
        var length by rememberSaveable { mutableStateOf(minutes) }
        var show by rememberSaveable { mutableStateOf(seconds) }
        var press by rememberSaveable { mutableStateOf(pressAction) }
        var liveDraft by rememberSaveable { mutableStateOf(live) }
        return object : ModuleEditor {
            override val dirty = length != minutes || show != seconds || press != pressAction || liveDraft != live
            override val valid = length in TimerDuration.minutes && show in SHOW_RANGE
            override val configuration = ModuleConfiguration {
                it.integer(MINUTES, length)
                it.integer(SECONDS, show)
                it.string(PRESS, press.name)
                it.boolean(LIVE, liveDraft)
            }

            override fun saved() {
                minutes = length
                seconds = show
                pressAction = press
                live = liveDraft
            }

            @Composable
            override fun Settings(editable: Boolean) {
                NumberStepper(stringResource(R.string.timer_minutes), length, TimerDuration.minutes, editable) {
                    length = it
                }
                DialChoice(
                    stringResource(R.string.timer_press_while_running),
                    press,
                    TimerPressAction.entries,
                    {
                        stringResource(
                            when (it) {
                                TimerPressAction.SHOW_REMAINING -> R.string.timer_press_show
                                TimerPressAction.CANCEL -> R.string.timer_press_cancel
                            },
                        )
                    },
                    editable,
                    { press = it },
                )
                CompanionSwitchRow(
                    stringResource(R.string.timing_live),
                    stringResource(R.string.timing_live_description),
                    liveDraft,
                    editable,
                ) { liveDraft = it }
                NumberStepper(stringResource(R.string.timing_show_seconds), show, SHOW_RANGE, editable) { show = it }
                Text(stringResource(R.string.timing_hands_guide))
            }
        }
    }

    private companion object {
        const val MINUTES = "timer.minutes"
        const val SECONDS = "timer.show_seconds"
        const val PRESS = "timer.press"
        const val LIVE = "timer.live"
        const val LIVE_STEP_MILLIS = 1_000L
        const val DEFAULT_SHOW_SECONDS = 8
        val SHOW_RANGE = 3..60
        const val MILLIS_PER_MINUTE = 60_000L
        const val ALARM_REPEATS = 3
        const val ALARM_PULSES = 3
        const val ALARM_GAP_MILLIS = 1_500L
    }
}
