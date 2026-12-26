package io.github.jonassjoh.kronaby.android.automation

import io.github.jonassjoh.kronaby.core.automation.AutomationKind

/** Intent names for Tasker, Automate, MacroDroid and similar apps. Documented in docs/features/automation.md. */
object AutomationContract {
    // Outgoing: a watch button assigned to the "Tasker / intent" module.
    const val EVENT_BUTTON = "io.github.jonassjoh.kronaby.BUTTON"
    const val EXTRA_BUTTON = "button"
    const val EXTRA_GESTURE = "gesture"
    const val EXTRA_COPY = "copy"
    const val EXTRA_KEY = "key"

    // Incoming commands; extras are in core AutomationExtras. Every command needs the token.
    const val EXTRA_TOKEN = "token"
    val actions: Map<String, AutomationKind> = mapOf(
        "io.github.jonassjoh.kronaby.VIBRATE" to AutomationKind.VIBRATE,
        "io.github.jonassjoh.kronaby.WATCH_DND" to AutomationKind.WATCH_DND,
        "io.github.jonassjoh.kronaby.SHOW" to AutomationKind.SHOW,
        "io.github.jonassjoh.kronaby.ALARM" to AutomationKind.ALARM,
    )
}
