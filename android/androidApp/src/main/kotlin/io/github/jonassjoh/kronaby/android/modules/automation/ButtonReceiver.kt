package io.github.jonassjoh.kronaby.android.modules.automation

import io.github.jonassjoh.kronaby.android.automation.randomSecret
import io.github.jonassjoh.kronaby.android.persistence.ModuleConfiguration
import io.github.jonassjoh.kronaby.android.persistence.ModulePreferences

/**
 * Who gets the button presses. With an [app] (package name) only that app does, and the [key] shows it that a press
 * is real. Without one every app can receive a press, so there is no key: it would be no secret.
 */
internal data class ButtonReceiver(val app: String = "", val key: String = "") {
    val packageName: String? get() = app.ifEmpty { null }

    /** [chosen] instead of this one. Each app gets a key of its own; going back to the [saved] app keeps that key. */
    fun choose(chosen: String, saved: ButtonReceiver): ButtonReceiver = when (chosen) {
        "" -> ButtonReceiver()
        app -> this
        saved.app -> saved
        else -> ButtonReceiver(chosen, randomSecret())
    }

    val configuration get() = ModuleConfiguration {
        it.string(APP, app)
        it.string(KEY, key)
    }

    companion object {
        private const val APP = "intent.receiver"
        private const val KEY = "intent.key"

        fun load(store: ModulePreferences?): ButtonReceiver {
            val app = store?.string(APP).orEmpty()
            val key = store?.string(KEY).orEmpty()
            return if (app.isEmpty() || key.isEmpty()) ButtonReceiver() else ButtonReceiver(app, key)
        }
    }
}
