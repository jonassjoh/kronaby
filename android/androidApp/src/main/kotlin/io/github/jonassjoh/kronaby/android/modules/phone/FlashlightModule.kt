package io.github.jonassjoh.kronaby.android.modules.phone

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.os.Looper
import io.github.jonassjoh.kronaby.android.R
import io.github.jonassjoh.kronaby.android.modules.ModuleEnvironment
import io.github.jonassjoh.kronaby.android.modules.WatchModule
import io.github.jonassjoh.kronaby.core.actions.ActionAssignment
import io.github.jonassjoh.kronaby.core.actions.ButtonActionFeature
import io.github.jonassjoh.kronaby.core.actions.WatchAction
import io.github.jonassjoh.kronaby.core.actions.WatchFeature
import io.github.jonassjoh.kronaby.core.connection.WatchSession
import io.github.jonassjoh.kronaby.core.protocol.WatchButtonEvent
import kotlinx.coroutines.Job

/** The phone's flashlight on/off. No permission needed for the torch. */
class FlashlightModule(
    private val context: Context,
    private val environment: ModuleEnvironment,
    override val action: WatchAction = WatchAction.FLASHLIGHT,
) : WatchModule {
    override val title = R.string.action_flashlight
    private var trigger: ButtonActionFeature? = null
    override val feature: WatchFeature? get() = trigger
    private val cameras = context.getSystemService(CameraManager::class.java)
    private var torchOn = false
    private val callback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            if (cameraId == torchCamera) torchOn = enabled
        }
    }
    private val torchCamera: String? by lazy {
        runCatching {
            cameras.cameraIdList.firstOrNull {
                cameras.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
        }.getOrNull()
    }

    init {
        runCatching { cameras.registerTorchCallback(callback, Handler(Looper.getMainLooper())) }
        // A removed copy's scope is cancelled; without this the camera service keeps the copy for the app's lifetime.
        environment.scope.coroutineContext[Job]?.invokeOnCompletion {
            runCatching { cameras.unregisterTorchCallback(callback) }
        }
    }

    override fun bind(session: WatchSession) {
        trigger = ButtonActionFeature(session, action)
    }

    override fun onEvent(event: WatchButtonEvent, assignment: ActionAssignment?) {
        if (environment.disconnecting() || trigger?.requested(event, assignment) != true) return
        val camera = torchCamera ?: run {
            environment.report(context.getString(R.string.flashlight_unavailable))
            return
        }
        environment.execute(action) {
            try {
                cameras.setTorchMode(camera, !torchOn)
            } catch (_: Exception) {
                environment.report(context.getString(R.string.flashlight_unavailable))
            }
        }
    }
}
