package io.github.jonassjoh.kronaby.android.app

import android.app.Application
import io.github.jonassjoh.kronaby.android.diagnostics.DiagnosticLog
import io.github.jonassjoh.kronaby.android.notifications.InstalledAppRepository
import io.github.jonassjoh.kronaby.android.widget.GestureWidget
import java.io.File
import kotlin.concurrent.thread

class KronabyApplication : Application() {
    private val slotPreferences by lazy { getSharedPreferences("watch-slots", MODE_PRIVATE) }

    /**
     * One runtime per watch slot, all running at the same time. Slots have stable IDs (0 = the original
     * single-watch slot), so any slot can be removed without shifting the settings of the others.
     */
    val runtimes: List<WatchRuntime> get() = slots

    private val createdSlots = lazy {
        slotIds().map(::createRuntime).toMutableList().also { created ->
            created.forEach { it.adoptSlotTitles() }
            // Logs of slots removed before they were deleted with the slot.
            val ids = created.map { it.slot }.toSet()
            thread(name = "diagnostic-log-cleanup", isDaemon = true) { DiagnosticLog.removeOrphans(filesDir, ids) }
        }
    }
    private val slots: MutableList<WatchRuntime> by createdSlots

    /** The saved slot IDs, readable without creating the runtimes (the boot receiver decides with them). */
    fun slotIds(): List<Int> {
        val stored = slotPreferences.getString(IDS, null)
        if (stored != null) {
            return stored.split(',').mapNotNull { it.trim().toIntOrNull() }.distinct().ifEmpty { listOf(0) }
        }
        return listOf(0)
    }

    private fun persist() {
        slotPreferences.edit().putString(IDS, slots.joinToString(",") { it.slot.toString() }).apply()
    }

    /** The watch the app's screens currently show. */
    val watchRuntime: WatchRuntime
        get() {
            val selected = slotPreferences.getInt(SELECTED, 0)
            return slots.firstOrNull { it.slot == selected } ?: slots.first()
        }

    /**
     * [watchRuntime], or null while no runtime exists yet. For callers that must not start the watches, such as
     * a broadcast from another app that was turned away.
     */
    val startedWatchRuntime: WatchRuntime? get() = if (createdSlots.isInitialized()) watchRuntime else null

    private val wornWatch by lazy {
        WornWatch(
            load = { slotPreferences.getLong(MOVED + it, 0) },
            save = { slot, at -> slotPreferences.edit().putLong(MOVED + slot, at).apply() },
        )
    }

    /**
     * With several watches connected, the copy of the phone's alarm rings only on the worn one. Shared by all
     * watches.
     */
    var alarmOnWornWatchOnly: Boolean
        get() = slotPreferences.getBoolean(ALARM_WORN_ONLY, true)
        set(value) = slotPreferences.edit().putBoolean(ALARM_WORN_ONLY, value).apply()

    /**
     * With several watches connected, notifications and calls vibrate only on the worn one. Shared by all
     * watches.
     */
    var notificationsOnWornWatchOnly: Boolean
        get() = slotPreferences.getBoolean(NOTIFICATIONS_WORN_ONLY, true)
        set(value) = slotPreferences.edit().putBoolean(NOTIFICATIONS_WORN_ONLY, value).apply()

    private fun worn(slot: Int) = wornWatch.worn(slot, slots.filter { it.connected }.map { it.slot })

    private fun createRuntime(slot: Int) = WatchRuntime(
        this,
        slot,
        addressInUseElsewhere = { address ->
            slots.any { it.slot != slot && it.currentAddress.equals(address, ignoreCase = true) }
        },
        moved = { wornWatch.moved(slot) },
        alarmWanted = { !alarmOnWornWatchOnly || worn(slot) },
        notificationsWanted = { !notificationsOnWornWatchOnly || worn(slot) },
        otherRuntimes = { slots.filter { it.slot != slot } },
    )

    fun selectSlot(slot: Int) {
        slotPreferences.edit().putInt(SELECTED, slot).apply()
    }

    /** Adds a slot for another simultaneously connected watch and shows it. */
    fun addSlot(): Int {
        val slot = (slots.maxOfOrNull { it.slot } ?: -1) + 1
        slots += createRuntime(slot)
        persist()
        selectSlot(slot)
        return slot
    }

    /**
     * Removes a slot, ends its runtime and drops its slot-level data (saved watch list, log, battery warning level,
     * titles from before they were kept per watch). The watch's own settings stay.
     */
    fun removeSlot(slot: Int): Boolean {
        if (slots.size <= 1) return false
        val runtime = slots.firstOrNull { it.slot == slot } ?: return false
        runtime.disconnect()
        runtime.close()
        slots.remove(runtime)
        persist()
        wornWatch.forget(slot)
        slotPreferences.edit().remove(MOVED + slot).apply()
        selectSlot(slots.first().slot)
        listOf("remembered-watch", "module-titles", "calibration").forEach { base ->
            deleteSharedPreferences(if (slot == 0) base else "$base-$slot")
        }
        GestureWidget.clear(this, slot)
        return true
    }

    override fun onCreate() {
        super.onCreate()
        // Keep the last crash's stack trace so the next start can put it into the diagnostics log.
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { crashFile(this).writeText(error.stackTraceToString().take(MAX_CRASH_CHARS)) }
            previous?.uncaughtException(thread, error)
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // This process often lives on for days behind the companion service; lists kept for the screens must not.
        if (level >= TRIM_MEMORY_UI_HIDDEN) InstalledAppRepository.release()
    }

    companion object {
        private const val MAX_CRASH_CHARS = 8_000
        private const val IDS = "ids"
        private const val SELECTED = "selected"
        private const val MOVED = "moved-"
        private const val ALARM_WORN_ONLY = "alarm_worn_only"
        private const val NOTIFICATIONS_WORN_ONLY = "notifications_worn_only"

        fun crashFile(application: Application): File = application.filesDir.resolve("last-crash.txt")
    }
}
