package io.github.jonassjoh.kronaby.android.automation

import io.github.jonassjoh.kronaby.core.automation.AutomationKind
import io.github.jonassjoh.kronaby.core.automation.AutomationRequest

/** What a broadcast from another app amounts to. Decided before any watch runtime is touched. */
internal sealed interface AutomationVerdict {
    /** Automation is off, the default: the broadcast is dropped unread. */
    data object Off : AutomationVerdict

    data object WrongToken : AutomationVerdict

    data object InvalidExtras : AutomationVerdict

    data class Accepted(val request: AutomationRequest) : AutomationVerdict

    companion object {
        /**
         * Any app can send these broadcasts, so [extra] may fail: an extra can hold an object of a class this app
         * does not have, or data built to break the reading in another way. Whatever is thrown, errors included,
         * such a broadcast is turned away like any other bad one instead of ending the process.
         */
        fun of(
            kind: AutomationKind,
            enabled: Boolean,
            accepts: (String?) -> Boolean,
            extra: (String) -> String?,
        ): AutomationVerdict {
            if (!enabled) return Off

            val token = runCatching { extra(AutomationContract.EXTRA_TOKEN) }.getOrNull()
            if (!accepts(token)) return WrongToken

            val request = runCatching { AutomationRequest.parse(kind, extra) }.getOrNull()
            return if (request == null) InvalidExtras else Accepted(request)
        }
    }
}

/**
 * Senders that are turned away (Automation off, wrong token) get one log line per [WINDOW_MILLIS]; the next line
 * says how many were left out.
 * Without the limit any app could push everything else out of the log.
 */
internal class AutomationRejectionLog(private val elapsedMillis: () -> Long) {
    private var lastLineAt: Long? = null
    private var leftOut = 0

    /** The line to log now, or null while the limit holds. */
    fun line(message: String): String? {
        val time = elapsedMillis()
        val last = lastLineAt
        if (last != null && time - last < WINDOW_MILLIS) {
            leftOut++
            return null
        }

        val line = if (leftOut == 0) message else "$message ($leftOut more not logged)"
        lastLineAt = time
        leftOut = 0
        return line
    }

    companion object {
        const val WINDOW_MILLIS = 60_000L
    }
}
