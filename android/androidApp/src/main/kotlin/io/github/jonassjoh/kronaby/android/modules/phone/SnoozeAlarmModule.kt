package io.github.jonassjoh.kronaby.android.modules.phone

import android.content.Context
import io.github.jonassjoh.kronaby.android.R
import io.github.jonassjoh.kronaby.android.alarm.PhoneAlarm
import io.github.jonassjoh.kronaby.android.modules.ModuleEnvironment
import io.github.jonassjoh.kronaby.android.modules.WatchModule
import io.github.jonassjoh.kronaby.core.actions.ActionAssignment
import io.github.jonassjoh.kronaby.core.actions.ButtonActionFeature
import io.github.jonassjoh.kronaby.core.actions.WatchAction
import io.github.jonassjoh.kronaby.core.actions.WatchFeature
import io.github.jonassjoh.kronaby.core.connection.WatchSession
import io.github.jonassjoh.kronaby.core.protocol.WatchButtonEvent
import io.github.jonassjoh.kronaby.core.protocol.WatchCommand
import io.github.jonassjoh.kronaby.core.protocol.WatchProtocol
import kotlinx.coroutines.launch

/** One gesture snoozes the ringing phone alarm; the watch's copy of it goes quiet with it. */
class SnoozeAlarmModule(
    private val context: Context,
    private val environment: ModuleEnvironment,
    override val action: WatchAction = WatchAction.SNOOZE_ALARM,
) : WatchModule {
    override val title = R.string.action_snooze_alarm
    override val description = R.string.action_snooze_alarm_description
    private var trigger: ButtonActionFeature? = null
    override val feature: WatchFeature? get() = trigger
    private var target: WatchSession? = null

    override fun bind(session: WatchSession) {
        target = session
        trigger = ButtonActionFeature(session, action)
    }

    override fun onEvent(event: WatchButtonEvent, assignment: ActionAssignment?) {
        if (environment.disconnecting() || trigger?.requested(event, assignment) != true) return
        val session = target
        // Not through environment.execute: snoozing the alarm only acts on the phone, so a watch busy with a
        // notification must not swallow the press. Pushers, Test now and macros check that the action is enabled.
        if (!PhoneAlarm.snooze(context)) {
            // The phone still rings, so the watch's copy is left ringing with it.
            environment.report(context.getString(R.string.snooze_alarm_failed))
            return
        }
        environment.phoneAlarmEnded()
        if (session != null && session.hasCommand(WatchCommand.VIBRATOR_END)) {
            environment.scope.launch {
                runCatching { session.send(WatchCommand.VIBRATOR_END, WatchProtocol::stopVibration) }
            }
        }
    }
}
