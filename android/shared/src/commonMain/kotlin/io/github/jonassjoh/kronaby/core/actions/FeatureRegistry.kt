package io.github.jonassjoh.kronaby.core.actions

import io.github.jonassjoh.kronaby.core.protocol.WatchButtonEvent

/** Dispatch policy only. Concrete features are supplied by the platform composition root. */
class FeatureRegistry(features: List<WatchFeature>, private val isEnabled: (WatchAction) -> Boolean = { true }) {
    val features: List<WatchFeature> = features.toList()

    init {
        require(this.features.map { it.action }.distinct().size == this.features.size) { "Duplicate module identity" }
    }

    fun execute(action: WatchAction, block: () -> Unit): Boolean {
        if (!isEnabled(action) || features.none { it.action == action }) return false
        block()
        return true
    }

    fun dispatchButtonEvent(
        event: WatchButtonEvent,
        activeAction: WatchAction? = null,
        dispatch: (WatchFeature, WatchButtonEvent) -> Unit,
    ) {
        // An active mode gets every event, and Emergency along with it: a press for help must never go unheard.
        // Except on a gesture the mode uses itself, where counting would call for help by accident.
        val claimed = features.any { it.action == activeAction && it.claims(event) }
        for (feature in features) {
            val urgent = feature.action.base == WatchAction.EMERGENCY && !claimed
            if (activeAction != null && feature.action != activeAction && !urgent) continue
            execute(feature.action) { dispatch(feature, event) }
        }
    }

    fun availability(action: WatchAction): FeatureAvailability = features.single { it.action == action }.availability()

    /** Lifecycle cleanup intentionally includes disabled instances. */
    fun onDisconnected() {
        features.forEach { it.onDisconnected() }
    }
}
