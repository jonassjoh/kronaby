package io.github.jonassjoh.kronaby.android.modules.media

import android.content.Context
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.github.jonassjoh.kronaby.android.R
import io.github.jonassjoh.kronaby.android.media.AndroidMediaPlaybackControl
import io.github.jonassjoh.kronaby.android.modules.ModuleEditor
import io.github.jonassjoh.kronaby.android.modules.ModuleEnvironment
import io.github.jonassjoh.kronaby.android.modules.WatchModule
import io.github.jonassjoh.kronaby.core.actions.ActionAssignment
import io.github.jonassjoh.kronaby.core.actions.MediaPreviousTrackFeature
import io.github.jonassjoh.kronaby.core.actions.VolumeFeature
import io.github.jonassjoh.kronaby.core.actions.VolumeInput
import io.github.jonassjoh.kronaby.core.actions.WatchAction
import io.github.jonassjoh.kronaby.core.actions.WatchFeature
import io.github.jonassjoh.kronaby.core.actions.repeatHeldVolume
import io.github.jonassjoh.kronaby.core.connection.WatchSession
import io.github.jonassjoh.kronaby.core.protocol.WatchButtonEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class MediaPreviousTrackModule(
    context: Context,
    environment: ModuleEnvironment,
    override val action: WatchAction = WatchAction.MEDIA_PREVIOUS_TRACK,
) : MediaModule<MediaPreviousTrackFeature>(
    context,
    environment,
    { MediaPreviousTrackFeature(it, action) },
    { feature, event, assignment, player -> feature.onEvent(event, assignment, player) },
) {
    override val title = R.string.action_previous_track
}

abstract class VolumeModule(private val context: Context, private val environment: ModuleEnvironment) : WatchModule {
    protected abstract val increase: Boolean
    private val playback = AndroidMediaPlaybackControl(context)
    private var volume: VolumeFeature? = null
    private var repeatJob: Job? = null
    override val feature: WatchFeature? get() = volume
    override val active get() = volume?.holding == true

    override fun bind(session: WatchSession) {
        deactivate()
        volume = VolumeFeature(session, action)
    }

    override fun onEvent(event: WatchButtonEvent, assignment: ActionAssignment?) {
        val target = volume ?: return
        // Process release even while another host operation is busy.
        if (environment.busy() && !target.holding) return
        when (target.onEvent(event, assignment)) {
            VolumeInput.NONE -> Unit

            VolumeInput.STOP_HOLD -> deactivate()

            VolumeInput.STEP -> step()

            VolumeInput.START_HOLD -> {
                environment.changed()
                if (!step()) {
                    return
                }
                repeatJob = environment.scope.launch {
                    try {
                        // A lost release must not leave the phone changing volume indefinitely.
                        repeatHeldVolume({ volume === target && target.holding }, ::step)
                    } finally {
                        if (repeatJob === coroutineContext[Job] && volume === target && target.holding) {
                            target.stop()
                            environment.changed()
                        }
                    }
                }
            }
        }
    }

    private fun step(): Boolean {
        if (environment.busy() || environment.disconnecting()) {
            deactivate()
            return false
        }
        return try {
            val executed = environment.execute(action) { playback.adjustVolume(increase) }
            if (!executed) deactivate()
            executed
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            deactivate()
            environment.report(context.getString(R.string.media_dispatch_failed))
            false
        }
    }

    override fun deactivate() {
        repeatJob?.cancel()
        volume?.stop()
        environment.changed()
    }
    override suspend fun cleanup() {
        deactivate()
        repeatJob?.join()
    }
    override fun onDisconnected() = deactivate()

    @Composable
    override fun rememberEditor(): ModuleEditor = object : ModuleEditor {
        @Composable
        override fun Guide() {
            Text(stringResource(R.string.volume_hold_guide))
        }
    }
}

class VolumeUpModule(
    context: Context,
    environment: ModuleEnvironment,
    override val action: WatchAction = WatchAction.VOLUME_UP,
) : VolumeModule(context, environment) {
    override val title = R.string.action_volume_up
    override val increase = true
}

class VolumeDownModule(
    context: Context,
    environment: ModuleEnvironment,
    override val action: WatchAction = WatchAction.VOLUME_DOWN,
) : VolumeModule(context, environment) {
    override val title = R.string.action_volume_down
    override val increase = false
}
