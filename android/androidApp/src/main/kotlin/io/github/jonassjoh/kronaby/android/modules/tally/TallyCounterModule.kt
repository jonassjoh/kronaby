package io.github.jonassjoh.kronaby.android.modules.tally

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jonassjoh.kronaby.android.R
import io.github.jonassjoh.kronaby.android.modules.ModuleEditor
import io.github.jonassjoh.kronaby.android.modules.ModuleEnvironment
import io.github.jonassjoh.kronaby.android.modules.WatchModule
import io.github.jonassjoh.kronaby.android.persistence.WatchActionStore
import io.github.jonassjoh.kronaby.android.ui.actions.ModuleModeEntry
import io.github.jonassjoh.kronaby.android.ui.actions.TallyControlGuide
import io.github.jonassjoh.kronaby.android.ui.actions.TallyCounterModeScreen
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionRow
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionSwitchRow
import io.github.jonassjoh.kronaby.android.ui.designsystem.SectionLabel
import io.github.jonassjoh.kronaby.core.actions.ActionAssignment
import io.github.jonassjoh.kronaby.core.actions.TallyCounter
import io.github.jonassjoh.kronaby.core.actions.TallyCounterFeature
import io.github.jonassjoh.kronaby.core.actions.TallyCounterSettings
import io.github.jonassjoh.kronaby.core.actions.WatchAction
import io.github.jonassjoh.kronaby.core.actions.WatchFeature
import io.github.jonassjoh.kronaby.core.connection.SessionState
import io.github.jonassjoh.kronaby.core.connection.WatchSession
import io.github.jonassjoh.kronaby.core.dial.HandAngles
import io.github.jonassjoh.kronaby.core.dial.WatchHandDisplay
import io.github.jonassjoh.kronaby.core.dial.syncModuleDisplay
import io.github.jonassjoh.kronaby.core.protocol.WatchButtonEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class TallyModuleState(
    val counter: TallyCounter = TallyCounter(),
    val settings: TallyCounterSettings = TallyCounterSettings(),
    val restoreRequired: Boolean = false,
    val exiting: Boolean = false,
)

/** Owns the tally worker queues, persistence, mode state and presentation for one runtime. */
class TallyCounterModule(
    private val environment: ModuleEnvironment,
    private val dials: WatchHandDisplay,
    override val action: WatchAction = WatchAction.TALLY_COUNTER,
) : WatchModule {
    override val title = R.string.action_counter
    override val description = R.string.action_counter_description
    private var counterFeature: TallyCounterFeature? = null
    override val feature: WatchFeature? get() = counterFeature
    private val mutableState = MutableStateFlow(TallyModuleState())
    val state = mutableState.asStateFlow()
    override val active get() = state.value.counter.active || state.value.exiting
    private val mutex = Mutex()
    override val working get() = mutex.isLocked
    private var session: WatchSession? = null
    private var preferences: TallyPreferences? = null
    private val displayUpdates = Channel<WatchSession>(Channel.CONFLATED)
    private val feedback = Channel<WatchSession>(FEEDBACK_QUEUE_CAPACITY)
    private val displayReady get() = session?.state?.value == SessionState.READY &&
        counterFeature?.availability()?.available == true

    /** Starting needs the main dial; leaving and recovery do not, so a lock never strands a saved marker. */
    val canDisplay get() = displayReady && dials.mainDialWritable

    init {
        environment.scope.launch {
            for (target in feedback) {
                mutex.withLock {
                    if (!isCurrent(target) || !state.value.settings.vibrateOnInput) return@withLock
                    try {
                        var eligible = false
                        environment.execute(action) { eligible = true }
                        if (eligible) counterFeature?.vibrateFeedback()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        environment.failConnection()
                        error.message?.let { environment.report(it) }
                            ?: environment.reportResource(R.string.tally_feedback_failed)
                    }
                }
            }
        }
        environment.scope.launch {
            for (target in displayUpdates) {
                mutex.withLock {
                    if (!isCurrent(target)) return@withLock
                    // Set by an earlier round: the counter's hands may already be on the watch.
                    val displayed = state.value.restoreRequired
                    try {
                        syncModuleDisplay(
                            active = { state.value.counter.active },
                            eligible = { environment.execute(action) {} },
                            restoreRequired = { state.value.restoreRequired },
                            show = {
                                val counter = state.value.counter
                                val hands = HandAngles(counter.hourDegrees, counter.minuteDegrees)
                                if (!dials.showMainHands(hands, action)) {
                                    // Not shown although it was before, or the connection is gone: a failed display.
                                    if (displayed || !isCurrent(target)) displayFailed()
                                    refuseStart()
                                }
                            },
                            restore = { if (!dials.restore(action, cleanup = true)) displayFailed() },
                            markRestore = ::markRestore,
                        )
                        if (!state.value.counter.active && !state.value.restoreRequired) {
                            mutableState.update { it.copy(exiting = false) }
                            environment.changed()
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        onDisconnected()
                        environment.failConnection()
                        error.message?.let { environment.report(it) }
                            ?: environment.reportResource(R.string.tally_display_failed)
                    }
                }
            }
        }
    }

    private fun isCurrent(target: WatchSession) = !environment.disconnecting() && target === session &&
        target.state.value == SessionState.READY

    override fun load(store: WatchActionStore?) {
        preferences = store?.let(::TallyPreferences)
        mutableState.value = TallyModuleState(
            counter = preferences?.counter() ?: TallyCounter(),
            settings = preferences?.settings() ?: TallyCounterSettings(),
            restoreRequired = preferences?.restoreRequired() ?: false,
        )
        environment.changed()
    }

    override fun bind(session: WatchSession) {
        this.session = session
        counterFeature = TallyCounterFeature(session, action)
    }

    override fun onEvent(event: WatchButtonEvent, assignment: ActionAssignment?) {
        val feature = counterFeature ?: return
        val current = state.value
        if (current.exiting) return
        if (!active && (!canDisplay || environment.busy() || current.restoreRequired)) return
        if (feature.wantsFeedback(current.counter, event, assignment, current.settings)) {
            session?.let {
                if (feedback.trySend(it).isFailure) environment.log("Counter feedback queue full; vibration skipped")
            }
        }
        val next = feature.onEvent(current.counter, event, assignment)
        if (next == current.counter) return
        updateCounter(next)
    }

    private fun updateCounter(counter: TallyCounter) {
        mutableState.update {
            it.copy(counter = counter, exiting = it.exiting || (it.counter.active && !counter.active))
        }
        preferences?.saveCounter(counter)
        environment.changed()
        requestDisplay()
    }

    fun start(): Boolean {
        var started = false
        environment.execute(action) {
            if (state.value.exiting) return@execute
            if (state.value.counter.active) {
                started = true
            } else if (canDisplay && !environment.busy() && !state.value.restoreRequired) {
                updateCounter(checkNotNull(counterFeature).start(state.value.counter))
                started = true
            }
        }
        return started
    }

    fun adjust(delta: Int) {
        environment.execute(action) {
            if (delta != -1 && delta != 1) return@execute
            if (!active || !canDisplay || environment.busy()) return@execute
            val next = counterFeature?.adjust(state.value.counter, delta) ?: return@execute
            if (next != state.value.counter) updateCounter(next)
        }
    }

    fun reset() {
        environment.execute(action) {
            if (!active || !canDisplay || environment.busy()) return@execute
            updateCounter(checkNotNull(counterFeature).reset(state.value.counter))
        }
    }

    override fun deactivate() {
        mutableState.update {
            it.copy(
                counter = it.counter.copy(active = false),
                exiting = it.exiting || it.counter.active || (it.restoreRequired && displayReady),
            )
        }
        environment.changed()
        requestDisplay()
    }

    fun returnToTime() {
        if (displayReady && !environment.busy() && !environment.disconnecting()) deactivate()
    }

    private fun requestDisplay() {
        session?.let { displayUpdates.trySend(it) }
    }

    /**
     * The display belongs to something else (a live stopwatch, notification or automation hands) and nothing of the
     * counter is on the watch: the counter stays off and no recovery is owed.
     */
    private suspend fun refuseStart() {
        markRestore(false)
        mutableState.update { it.copy(counter = it.counter.copy(active = false)) }
        environment.reportResource(R.string.save_blocked_busy)
    }

    /** Has no text of its own, so the user gets the counter's message for a failed display. */
    private fun displayFailed(): Nothing = throw IllegalStateException()

    private suspend fun markRestore(required: Boolean) {
        if (state.value.restoreRequired == required) return
        val targetPreferences = checkNotNull(preferences)
        withContext(Dispatchers.IO) { targetPreferences.markRestore(required) }
        mutableState.update { it.copy(restoreRequired = required) }
    }

    override suspend fun cleanup() = mutex.withLock {
        if (state.value.restoreRequired && displayReady) {
            try {
                check(dials.restore(action, cleanup = true))
                markRestore(false)
                mutableState.update { it.copy(exiting = false) }
                environment.changed()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                environment.reportResource(R.string.tally_restore_unconfirmed)
            }
        }
    }

    override fun onDisconnected() {
        counterFeature?.onDisconnected()
        mutableState.update { it.copy(counter = it.counter.copy(active = false), exiting = false) }
        environment.changed()
    }

    @Composable
    override fun rememberEditor(): ModuleEditor {
        val current by state.collectAsStateWithLifecycle()
        val host by environment.state.collectAsStateWithLifecycle()
        var feedbackDraft by rememberSaveable { mutableStateOf(current.settings.vibrateOnInput) }
        val settings = TallyCounterSettings(feedbackDraft)
        return object : ModuleEditor {
            override val dirty = settings != current.settings
            override val configuration = TallyPreferences.configuration(settings)
            override fun saved() {
                mutableState.update { it.copy(settings = settings) }
            }

            @Composable
            override fun Entry(needsSave: Boolean, onOpen: () -> Unit) {
                ModuleModeEntry(
                    stringResource(R.string.open_counter),
                    enabled = host.moduleEnablement.isEnabled(action) &&
                        (active || (canDisplay && !host.busy && !current.restoreRequired)),
                    needsSave = needsSave,
                    onOpen = { if (start()) onOpen() },
                )
            }

            @Composable
            override fun Settings(editable: Boolean) {
                if (!dials.mainDialWritable) Text(stringResource(R.string.dial_main_locked))
                CompanionSwitchRow(
                    stringResource(R.string.tally_feedback_title),
                    stringResource(R.string.tally_feedback_description),
                    checked = feedbackDraft,
                    onChange = { feedbackDraft = it },
                    enabled = editable,
                )
            }

            @Composable
            override fun Guide() {
                TallyControlGuide()
            }
        }
    }

    @Composable
    override fun Mode() {
        TallyCounterModeScreen(this, environment.state)
    }

    @Composable
    override fun Recovery() {
        val current by state.collectAsStateWithLifecycle()
        val host by environment.state.collectAsStateWithLifecycle()
        if (current.counter.active || current.restoreRequired) {
            Column {
                SectionLabel(stringResource(title))
                Text(stringResource(if (current.counter.active) R.string.tally_active else R.string.tally_recovery))
                CompanionRow(
                    stringResource(if (current.counter.active) R.string.tally_exit else R.string.return_to_time),
                    onClick = { if (active) deactivate() else returnToTime() },
                    enabled = displayReady && !host.busy,
                )
            }
        }
    }

    private companion object {
        const val FEEDBACK_QUEUE_CAPACITY = 32
    }
}
