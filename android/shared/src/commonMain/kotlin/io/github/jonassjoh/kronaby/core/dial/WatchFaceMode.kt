package io.github.jonassjoh.kronaby.core.dial

/**
 * Who keeps the watch face and clock. `comp_def` modes cannot be read back, so this app either owns the face
 * (Managed), only puts back a chosen face after its own temporary displays (Restore only), or never writes it (Off).
 */
enum class WatchFaceMode { MANAGED, RESTORE_ONLY, OFF }

/** Why DialController wants to write. Background covers connect, save, actions, time broadcasts and the loop. */
enum class DialSyncTrigger { BACKGROUND, TEMPORARY, RESTORE }

data class DialSyncPlan(val face: Boolean, val clock: Boolean)

/**
 * Restore only writes `datetime` only when it puts the face back (if [DialConfiguration.restoreSetsTime]), never
 * `timezone`; Off writes nothing (tally falls back to normal time).
 */
fun DialConfiguration.syncPlan(trigger: DialSyncTrigger): DialSyncPlan = when (mode) {
    WatchFaceMode.MANAGED -> DialSyncPlan(face = configured, clock = configured)

    WatchFaceMode.RESTORE_ONLY -> DialSyncPlan(
        face = trigger != DialSyncTrigger.BACKGROUND,
        clock = trigger == DialSyncTrigger.RESTORE && restoreSetsTime,
    )

    WatchFaceMode.OFF -> DialSyncPlan(face = false, clock = false)
}

/**
 * Return-to choices are watch-owned: they keep working without updates from the phone. Remote content (weather,
 * sun, world time, phone battery) needs continuous writes, which Restore only never makes.
 */
fun returnToContent(content: DialContent): Boolean {
    val feature = dialFeature(content)
    return feature.requirement == DialRequirement.CLOCK || feature.nativeMode != null
}
