package io.github.jonassjoh.kronaby.android.modules.phone

import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import io.github.jonassjoh.kronaby.android.R
import io.github.jonassjoh.kronaby.android.modules.ModuleEditor
import io.github.jonassjoh.kronaby.android.modules.ModuleEnvironment
import io.github.jonassjoh.kronaby.android.modules.WatchModule
import io.github.jonassjoh.kronaby.android.modules.feedback.sendWatchFeedback
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionIcon
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionRow
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionSymbol
import io.github.jonassjoh.kronaby.core.actions.ActionAssignment
import io.github.jonassjoh.kronaby.core.actions.PhoneDndFeature
import io.github.jonassjoh.kronaby.core.actions.PhoneDoNotDisturb
import io.github.jonassjoh.kronaby.core.actions.WatchAction
import io.github.jonassjoh.kronaby.core.actions.WatchFeature
import io.github.jonassjoh.kronaby.core.actions.settled
import io.github.jonassjoh.kronaby.core.connection.WatchSession
import io.github.jonassjoh.kronaby.core.protocol.WatchButtonEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Phone Do Not Disturb on/off. One pulse = now on, two pulses = now off. */
class PhoneDndModule(
    private val context: Context,
    private val environment: ModuleEnvironment,
    override val action: WatchAction = WatchAction.PHONE_DND,
) : WatchModule {
    override val title = R.string.action_phone_dnd
    override val description = R.string.action_phone_dnd_description
    private var dndFeature: PhoneDndFeature? = null
    private var session: WatchSession? = null
    override val feature: WatchFeature? get() = dndFeature
    private val policy = context.getSystemService(NotificationManager::class.java)
    private val dnd = object : PhoneDoNotDisturb {
        override var active: Boolean
            get() = policy.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
            set(value) {
                check(policy.isNotificationPolicyAccessGranted)
                policy.setInterruptionFilter(
                    if (value) {
                        NotificationManager.INTERRUPTION_FILTER_PRIORITY
                    } else {
                        NotificationManager.INTERRUPTION_FILTER_ALL
                    },
                )
            }
    }

    override fun bind(session: WatchSession) {
        this.session = session
        dndFeature = PhoneDndFeature(session, action)
    }

    override fun onEvent(event: WatchButtonEvent, assignment: ActionAssignment?) {
        if (environment.busy() || environment.disconnecting()) return
        val target = dndFeature ?: return
        val watch = session ?: return
        var result: Boolean? = null
        try {
            environment.execute(action) { result = target.onEvent(event, assignment, dnd) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            val reason = if (policy.isNotificationPolicyAccessGranted) {
                R.string.phone_dnd_failed
            } else {
                R.string.mute_phone_access
            }
            environment.report(context.getString(reason))
            return
        }
        val wanted = result ?: return
        environment.scope.launch {
            // The pulses follow what the phone reports, not what was asked for.
            val now = dnd.settled(wanted)
            if (now != wanted) environment.report(context.getString(unchangedReason(now)))
            sendWatchFeedback(
                watch,
                if (now) 1 else 2,
                eligible = {
                    var allowed = false
                    if (session === watch &&
                        !environment.disconnecting()
                    ) {
                        environment.execute(action) { allowed = true }
                    }
                    allowed
                },
                failed = {},
            )
        }
    }

    /** Since Android 15 an app can only end the Do Not Disturb it started itself; one set on the phone stays on. */
    private fun unchangedReason(stillOn: Boolean): Int =
        if (stillOn && Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            R.string.phone_dnd_still_on
        } else {
            R.string.phone_dnd_failed
        }

    @Composable
    override fun rememberEditor(): ModuleEditor = object : ModuleEditor {
        @Composable
        override fun Guide() {
            CompanionRow(stringResource(R.string.mute_phone_access), onClick = {
                try {
                    context.startActivity(
                        Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK,
                        ),
                    )
                } catch (_: ActivityNotFoundException) {
                    environment.report(context.getString(R.string.phone_dnd_failed))
                }
            }, trailing = { CompanionIcon(CompanionSymbol.CHEVRON) })
        }
    }
}
