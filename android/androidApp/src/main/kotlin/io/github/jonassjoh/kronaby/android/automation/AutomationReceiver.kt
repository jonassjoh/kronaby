package io.github.jonassjoh.kronaby.android.automation

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import io.github.jonassjoh.kronaby.android.app.KronabyApplication

/**
 * Exported on purpose so Tasker & co. can reach it. Nothing happens unless Automation is enabled and the
 * token matches, and only watch settings this app already manages can be changed.
 */
class AutomationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val kind = AutomationContract.actions[intent.action] ?: return
        val app = context.applicationContext as? KronabyApplication ?: return
        val preferences = AutomationPreferences(app)
        fun extra(name: String): String? = intent.extras?.get(name)?.toString()?.trim()?.takeIf { it.isNotEmpty() }

        when (val verdict = AutomationVerdict.of(kind, preferences.enabled, preferences::accepts, ::extra)) {
            // Dropped unread. The line tells someone setting up Tasker why nothing happens.
            AutomationVerdict.Off -> turnedAway(app, "Automation ${kind.name} ignored: Automation is off")

            AutomationVerdict.WrongToken -> turnedAway(app, "Automation ${kind.name} rejected: wrong token")

            AutomationVerdict.InvalidExtras ->
                app.watchRuntime.automationLog("Automation ${kind.name} ignored: invalid extras")

            // Commands go to every connected watch.
            is AutomationVerdict.Accepted -> app.runtimes.forEach { it.automation(verdict.request) }
        }
    }

    /** Not authenticated: the watch runtimes are not created for it, and the log line is limited. */
    private fun turnedAway(app: KronabyApplication, message: String) {
        val runtime = app.startedWatchRuntime ?: return
        val line = rejections.line(message) ?: return
        runtime.automationLog(line)
    }

    private companion object {
        // Shared by all broadcasts: Android creates a receiver object for each one, always on the main thread.
        val rejections = AutomationRejectionLog(SystemClock::elapsedRealtime)
    }
}
