package io.github.jonassjoh.kronaby.android.modules.phone

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.github.jonassjoh.kronaby.android.R
import io.github.jonassjoh.kronaby.android.modules.ModuleEditor
import io.github.jonassjoh.kronaby.android.modules.ModuleEnvironment
import io.github.jonassjoh.kronaby.android.modules.WatchModule
import io.github.jonassjoh.kronaby.android.notifications.CallSoundAccess
import io.github.jonassjoh.kronaby.android.notifications.NotificationAccess
import io.github.jonassjoh.kronaby.android.notifications.phoneIsRinging
import io.github.jonassjoh.kronaby.android.notifications.phoneStateAccess
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionIcon
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionRow
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionSymbol
import io.github.jonassjoh.kronaby.core.actions.ActionAssignment
import io.github.jonassjoh.kronaby.core.actions.PhoneActionFeature
import io.github.jonassjoh.kronaby.core.actions.WatchAction
import io.github.jonassjoh.kronaby.core.actions.WatchFeature
import io.github.jonassjoh.kronaby.core.connection.SessionState
import io.github.jonassjoh.kronaby.core.connection.WatchSession
import io.github.jonassjoh.kronaby.core.protocol.WatchButtonEvent

class QuietCallModule(
    private val context: Context,
    private val environment: ModuleEnvironment,
    override val action: WatchAction = WatchAction.QUIET_CALL,
) : WatchModule {
    override val title = R.string.quiet_call_title
    override val description = R.string.quiet_call_description
    private var trigger: PhoneActionFeature? = null
    override val feature: WatchFeature? get() = trigger
    private val controller = CallSilenceController(
        environment.scope,
        CallSoundAccess.requests,
        { phoneIsRinging(context) },
        { environment.report(context.getString(R.string.quiet_call_release_failed)) },
        SystemClock::elapsedRealtime,
    )

    override fun bind(session: WatchSession) {
        deactivate()
        trigger = PhoneActionFeature(session, action)
    }

    override fun deactivate() {
        controller.stop()
    }

    override fun onDisconnected() = deactivate()

    override fun onEvent(event: WatchButtonEvent, assignment: ActionAssignment?) {
        if (trigger?.requested(event, assignment) == true) request()
    }

    private fun request() {
        if (environment.disconnecting()) return
        if (!NotificationAccess.granted(context) || !phoneStateAccess(context)) {
            environment.report(context.getString(R.string.quiet_call_permissions))
            return
        }
        // Not through environment.busy or execute: the request only acts on the phone, and the watch is busy with
        // the call's own vibration just when this is pressed. A ready watch and an enabled action are still needed.
        val host = environment.state.value
        if (host.connection != SessionState.READY || !host.moduleEnablement.isEnabled(action)) return
        if (controller.request()) {
            environment.report(context.getString(R.string.quiet_call_requested))
        } else {
            environment.report(context.getString(R.string.quiet_call_unavailable))
        }
    }

    @Composable
    override fun rememberEditor(): ModuleEditor {
        val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
        return object : ModuleEditor {
            @Composable
            override fun Guide() {
                CompanionRow(stringResource(R.string.quiet_call_phone_access), onClick = {
                    permission.launch(Manifest.permission.READ_PHONE_STATE)
                })
                CompanionRow(stringResource(R.string.quiet_call_notification_access), onClick = {
                    try {
                        context.startActivity(
                            Intent(
                                Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS,
                            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    } catch (_: ActivityNotFoundException) {
                        environment.report(context.getString(R.string.quiet_call_unavailable))
                    }
                }, trailing = { CompanionIcon(CompanionSymbol.CHEVRON) })
                CompanionRow(stringResource(R.string.quiet_call_try), onClick = ::request)
                CompanionRow(stringResource(R.string.quiet_call_release), onClick = { controller.stop() })
            }
        }
    }
}
