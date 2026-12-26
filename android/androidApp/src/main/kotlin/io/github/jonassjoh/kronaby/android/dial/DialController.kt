package io.github.jonassjoh.kronaby.android.dial

import android.app.LocaleManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import io.github.jonassjoh.kronaby.android.R
import io.github.jonassjoh.kronaby.android.app.LabState
import io.github.jonassjoh.kronaby.android.persistence.WatchActionStore
import io.github.jonassjoh.kronaby.core.actions.WatchAction
import io.github.jonassjoh.kronaby.core.connection.SessionState
import io.github.jonassjoh.kronaby.core.connection.WatchSession
import io.github.jonassjoh.kronaby.core.dial.DialCapabilities
import io.github.jonassjoh.kronaby.core.dial.DialConfiguration
import io.github.jonassjoh.kronaby.core.dial.DialContent
import io.github.jonassjoh.kronaby.core.dial.DialInput
import io.github.jonassjoh.kronaby.core.dial.DialRequirement
import io.github.jonassjoh.kronaby.core.dial.DialSettings
import io.github.jonassjoh.kronaby.core.dial.DialSyncTrigger
import io.github.jonassjoh.kronaby.core.dial.DialWriter
import io.github.jonassjoh.kronaby.core.dial.DisplayOwnership
import io.github.jonassjoh.kronaby.core.dial.HandAngles
import io.github.jonassjoh.kronaby.core.dial.WatchFaceMode
import io.github.jonassjoh.kronaby.core.dial.WatchHandDisplay
import io.github.jonassjoh.kronaby.core.dial.WeatherSnapshot
import io.github.jonassjoh.kronaby.core.dial.dateDialAvailable
import io.github.jonassjoh.kronaby.core.dial.dateDialSlotAvailable
import io.github.jonassjoh.kronaby.core.dial.dayOfWeekDialAvailable
import io.github.jonassjoh.kronaby.core.dial.dayOfWeekDialSlotAvailable
import io.github.jonassjoh.kronaby.core.dial.dayProgressPercent
import io.github.jonassjoh.kronaby.core.dial.dialFeature
import io.github.jonassjoh.kronaby.core.dial.dialSlotPossible
import io.github.jonassjoh.kronaby.core.dial.displayWrite
import io.github.jonassjoh.kronaby.core.dial.forwardTimeDifference
import io.github.jonassjoh.kronaby.core.dial.moonCyclePercent
import io.github.jonassjoh.kronaby.core.dial.percentageDialSlotAvailable
import io.github.jonassjoh.kronaby.core.dial.phoneBatteryDialAvailable
import io.github.jonassjoh.kronaby.core.dial.stepsDialAvailable
import io.github.jonassjoh.kronaby.core.dial.syncPlan
import io.github.jonassjoh.kronaby.core.dial.uvDialScale
import io.github.jonassjoh.kronaby.core.dial.yearProgressPercent
import io.github.jonassjoh.kronaby.core.protocol.WatchCommand
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

data class DialState(
    val configuration: DialConfiguration = DialConfiguration(),
    val capabilities: DialCapabilities = DialCapabilities(),
    val canSetDials: Boolean = false,
    val canSetClock: Boolean = false,
    val canSetWorldTime: Boolean = false,
    val canSetWeather: Boolean = false,
    val canSetSteps: Boolean = false,
    val canSetDate: Boolean = false,
    val canSetDayOfWeek: Boolean = false,
    val canSetPhoneBattery: Boolean = false,
    val location: WeatherLocation? = null,
    val weather: WeatherSnapshot? = null,
    val searching: Boolean = false,
    val results: List<WeatherLocation> = emptyList(),
    val busy: Boolean = false,
    val message: Int? = null,
    val previews: List<String> = emptyList(),
    // What was last written per face, for the home-screen watch preview; restored when the watch is loaded.
    val shown: ShownFace = ShownFace(),
) {
    /**
     * Faces the saved lock lets this app change; an unknown face count assumes the protocol's three, so that main
     * hands (tally, notification hands, timer) do not depend on a readable layout. Faces are only written as a
     * whole where the layout is known ([canSetDials]).
     */
    val writableFaces: Int
        get() = configuration.access.writableFaces(capabilities.faceCount.takeIf { it > 0 } ?: DialWriter.MAX_FACES)

    fun dialLocked(index: Int): Boolean = index >= writableFaces
}

/** One serialized owner for persistent dials and temporary overrides, separate from button dispatch. */
class DialController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val host: StateFlow<LabState>,
    private val disconnecting: () -> Boolean,
    private val failConnection: () -> Unit,
    private val blocked: () -> Boolean = { false },
) : WatchHandDisplay {
    private val mutableState = MutableStateFlow(DialState())
    val state = mutableState.asStateFlow()
    private var session: WatchSession? = null
    private var preferences: DialPreferences? = null
    private val mutex = Mutex()
    private val weatherService = OpenMeteoWeather()
    private val calendar = NextCalendarEvent(context)
    private val phoneBattery = PhoneBatterySource(context)
    private var lastWeatherAttempt = 0L
    private var lastAirAttempt = 0L
    private var lastClockWrite = 0L
    private var clockSignature = ""
    private var lastFrame: DialFrame? = null
    private var override: Triple<Int, DialSettings, WatchAction>? = null
    private var temporaryHands: Map<Int, HandAngles> = emptyMap()
    private val ownership = DisplayOwnership()
    private val temporaryPower = TemporaryDisplayPower.create(context)
    private var writer: DialWriter? = null

    // The preview's face as kept in the preferences, and whether the face on the watch is a temporary one.
    private var storedShown: ShownFace? = null
    private var shownStoredAt = 0L
    private var showingTemporary = false

    // A temporary face or main hands were written and not yet put back; kept per watch, see DialPreferences.
    private var displayPending = false
    val working get() = mutex.isLocked

    init {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_DATE_CHANGED)
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                lastClockWrite = 0
                requestSync()
            }
        }
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            context.registerReceiver(receiver, filter)
        }
        // The scope ends when the watch slot is removed.
        scope.coroutineContext[Job]?.invokeOnCompletion { runCatching { context.unregisterReceiver(receiver) } }
        scope.launch {
            while (true) {
                delay(30_000)
                // Remote clock hands and sunrise/sunset selection are refreshed while the connection is retained.
                backgroundSync()
            }
        }
    }

    fun load(store: WatchActionStore?) {
        temporaryPower.clear()
        val previous = state.value
        preferences = store?.let(::DialPreferences)
        override = null
        temporaryHands = emptyMap()
        ownership.disconnected()
        lastWeatherAttempt = 0
        lastAirAttempt = 0
        lastClockWrite = 0
        lastFrame = null
        val location = preferences?.location()
        storedShown = preferences?.shown()
        shownStoredAt = 0
        showingTemporary = false
        displayPending = preferences?.displayPending() ?: false
        mutableState.value = DialState(
            configuration = preferences?.load() ?: DialConfiguration(),
            location = location,
            // Every connection loads the watch again; a forecast for the same city is still good and not fetched twice.
            weather = previous.weather.takeIf { location != null && location == previous.location },
            shown = storedShown ?: ShownFace(),
        )
    }

    fun bind(target: WatchSession) {
        session = target
        // Every dial write goes through this writer, which applies the saved lock at write time.
        writer = DialWriter(target) { state.value.writableFaces }
        lastClockWrite = 0
        lastFrame = null
    }

    fun ready() {
        val target = session ?: return
        val caps = target.dialCapabilities
        val defaults = caps.faceCount in 1..3 && target.hasCommand(WatchCommand.DEFAULT_COMPLICATIONS)
        val remote = defaults && caps.remoteDataFix && target.hasCommand(WatchCommand.REMOTE_DATA)
        mutableState.value = state.value.copy(
            capabilities = caps,
            canSetDials = defaults,
            canSetClock = target.hasCommand(WatchCommand.DATETIME),
            canSetWorldTime = defaults && (remote || target.hasCommand(WatchCommand.TIMEZONE)),
            canSetWeather = remote,
            canSetSteps = stepsDialAvailable(caps, target::hasCommand, 0),
            canSetDate = dateDialAvailable(caps, target::hasCommand, 0),
            canSetDayOfWeek = (1 until caps.faceCount).any { dayOfWeekDialAvailable(caps, target::hasCommand, it) },
            canSetPhoneBattery = phoneBatteryDialAvailable(caps, target::hasCommand, 0),
            shown = state.value.shown.copy(faces = caps.faceCount, twentyFourHourDials = caps.twentyFourHourDials),
        )
        if (!showingTemporary) storeShown()
        requestSync()
    }

    fun calibrationEnded() {
        lastClockWrite = 0
        lastFrame = null
        requestSync()
    }

    fun disconnected() {
        temporaryPower.clear()
        override = null
        temporaryHands = emptyMap()
        ownership.disconnected()
        writer?.reset()
        lastFrame = null
        // Values written since the last periodic save are kept now, so the next start shows the latest ones.
        if (!showingTemporary) storeShown(force = true)
        mutableState.value = state.value.copy(
            canSetDials = false,
            canSetClock = false,
            canSetWorldTime = false,
            canSetWeather = false,
            canSetSteps = false,
            canSetDate = false,
            canSetDayOfWeek = false,
            canSetPhoneBattery = false,
            busy = false,
        )
    }

    fun save(configuration: DialConfiguration): Boolean {
        if (preferences == null || host.value.activeAction != null || host.value.busy || state.value.busy ||
            disconnecting()
        ) {
            return false
        }
        val configured = configuration.copy(configured = true)
        if (configured.mode != WatchFaceMode.OFF && host.value.connection == SessionState.READY &&
            !supported(configured)
        ) {
            mutableState.value = state.value.copy(message = R.string.dial_unsupported_selection)
            return false
        }
        val previous = state.value.configuration
        val faceChanged = configured.dials != previous.dials || configured.mode != previous.mode ||
            configured.access != previous.access
        preferences?.save(configured)
        // The page confirms a save itself. Only Managed writes now; otherwise the watch keeps its current face.
        mutableState.value = state.value.copy(
            configuration = configured,
            previews = if (configured.managed) state.value.previews else emptyList(),
            message = null,
            // What was written for the old face says nothing about the new one.
            shown = if (faceChanged) state.value.shown.cleared() else state.value.shown,
        )
        if (faceChanged) {
            showingTemporary = false
            storeShown(force = true)
        }
        lastClockWrite = 0
        requestSync()
        return true
    }

    /**
     * Keeps the preview's face for the next start. A changed layout is saved at once; remote values drift all
     * day (battery, sensors), so those are saved only now and then and when the watch disconnects.
     */
    private fun storeShown(force: Boolean = false) {
        val store = preferences ?: return
        val current = state.value.shown.copy(dials = emptyList())
        val stored = storedShown
        if (current == stored) return
        val now = Instant.now().epochSecond
        val drifted = stored != null && current.sameLayout(stored)
        if (!force && drifted && now - shownStoredAt in 0 until SHOWN_STORE_SECONDS) return

        // Only a display cache: failing to keep it must never disturb a dial write.
        if (runCatching { store.saveShown(current) }.isFailure) return
        storedShown = current
        shownStoredAt = now
    }

    fun supports(content: DialContent, index: Int = 0, mode: WatchFaceMode = state.value.configuration.mode): Boolean {
        val dial = state.value
        val caps = dial.capabilities
        return when (dialFeature(content).requirement) {
            DialRequirement.CLOCK -> dial.canSetClock

            // Restore only never writes the native world-time offset, so world time needs remote hands there.
            DialRequirement.WORLD_TIME ->
                if (mode == WatchFaceMode.RESTORE_ONLY) dial.canSetWeather else dial.canSetWorldTime

            DialRequirement.REMOTE_DATA -> dial.canSetWeather

            DialRequirement.UV_INDEX -> dial.canSetWeather && uvDialScale(caps, index) != null

            DialRequirement.DAY_OF_WEEK -> dial.canSetDayOfWeek && dayOfWeekDialSlotAvailable(caps, index)

            DialRequirement.DATE -> dial.canSetDate && dateDialSlotAvailable(caps, index)

            DialRequirement.STEPS -> dial.canSetSteps && percentageDialSlotAvailable(caps, index)

            DialRequirement.PHONE_BATTERY -> dial.canSetPhoneBattery && percentageDialSlotAvailable(caps, index)

            DialRequirement.PERCENT -> dial.canSetWeather && percentageDialSlotAvailable(caps, index)

            DialRequirement.MAIN_HANDS -> dial.canSetWeather && dialSlotPossible(content, index)
        }
    }

    /** Locked dials are never written, so their saved content does not need to be supported. */
    private fun supported(configuration: DialConfiguration): Boolean {
        val restoreOnly = configuration.mode == WatchFaceMode.RESTORE_ONLY
        if (!state.value.canSetClock && !restoreOnly) return false
        val count = configuration.access.writableFaces(state.value.capabilities.faceCount.coerceAtLeast(1))
        val dials = configuration.writtenDials().take(count)
        if (!state.value.canSetDials) {
            return !restoreOnly && dials.all { dialFeature(it.content).requirement == DialRequirement.CLOCK }
        }
        if (!dials.withIndex().all { (index, dial) -> supports(dial.content, index, configuration.mode) }) {
            return false
        }
        if (!state.value.canSetWeather) {
            // Native timezone is one global offset. Multiple independent world clocks need remote data.
            val zones = dials.filter { dialFeature(it.content).requirement == DialRequirement.WORLD_TIME }
                .map(::worldZone).toSet()
            if (zones.size > 1) return false
        }
        return true
    }

    fun search(query: String) {
        if (state.value.searching || query.trim().length !in 2..120) return
        val store = preferences
        mutableState.value = state.value.copy(searching = true, results = emptyList(), message = null)
        scope.launch {
            try {
                val results = weatherService.search(query)
                if (store !== preferences) return@launch
                mutableState.value = state.value.copy(
                    results = results,
                    message = if (results.isEmpty()) R.string.dial_no_places else null,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (store === preferences) mutableState.value = state.value.copy(message = R.string.dial_weather_failed)
            } finally {
                if (store === preferences) mutableState.value = state.value.copy(searching = false)
            }
        }
    }

    fun selectLocation(location: WeatherLocation) {
        if (preferences == null || state.value.busy || host.value.activeAction != null) return
        preferences?.saveLocation(location)
        lastWeatherAttempt = 0
        lastAirAttempt = 0
        mutableState.value = state.value.copy(location = location, weather = null, results = emptyList())
        requestSync()
    }

    /**
     * Background sync: connect, save, finished actions, time broadcasts. Only Managed writes for these, except for
     * a display that was cut off.
     */
    fun requestSync() {
        scope.launch { backgroundSync() }
    }

    private suspend fun backgroundSync() {
        // In Managed this writes the saved face and with it puts back a display that was cut off.
        sync(override?.third)
        // Still owed where that sync writes no face (or could not write this one), with nothing owning the display
        // any more: the connection was lost or the app closed while it was up.
        if (displayPending && ownership.owner == null && override == null) recoverDisplay()
    }

    /**
     * Puts back a display that was cut off, with the write its own restore makes in this mode: the saved or
     * return-to face, or main-dial time without one. A busy watch is tried again with the next background sync.
     */
    private suspend fun recoverDisplay(cleanup: Boolean = false) {
        val target = session ?: return
        if (state.value.canSetDials && state.value.configuration.syncPlan(DialSyncTrigger.RESTORE).face) {
            sync(cleanup = cleanup, trigger = DialSyncTrigger.RESTORE)
            return
        }
        if (host.value.busy && !cleanup) return
        mutex.withLock {
            if (!displayPending || !eligible(target, null, cleanup)) return@withLock
            lastFrame = null
            val returned = displayWrite(failed = { writeFailed(target) }) {
                checkNotNull(writer).returnToTime()
                true
            }
            if (returned) displayRestored()
        }
    }

    /** Before an app-side disconnect: whatever a notification, reminder or automation still shows is put back. */
    suspend fun cleanup() {
        val owner = ownership.owner
        if (owner != null) {
            restore(owner, cleanup = true)
        } else if (displayPending) {
            recoverDisplay(cleanup = true)
        }
    }

    /**
     * Kept before the first write of a temporary face or of main hands, so that their restore is still owed after a
     * lost connection or a new start of the app. Failing to keep it must not stop the display.
     */
    private fun markDisplayPending() {
        if (displayPending) return
        displayPending = true
        runCatching { preferences?.saveDisplayPending(true) }
    }

    private fun displayRestored() {
        if (!displayPending) return
        displayPending = false
        runCatching { preferences?.saveDisplayPending(false) }
    }

    private fun eligible(target: WatchSession, owner: WatchAction?, cleanup: Boolean): Boolean =
        session === target && target.state.value == SessionState.READY && !blocked() &&
            ownership.allows(owner) && (cleanup || !disconnecting()) &&
            (host.value.activeAction == null || host.value.activeAction == owner)

    override val mainDialWritable: Boolean get() = state.value.writableFaces >= 1

    /** Fixed main-hand display also works before the user has configured a saved watch face. */
    override suspend fun showMainHands(hands: HandAngles, owner: WatchAction): Boolean {
        val target = session ?: return false
        // Without these commands the hands cannot be moved (DialWriter.showMain would fail after claiming).
        val commands = target.hasCommand(WatchCommand.DEFAULT_COMPLICATIONS) &&
            target.hasCommand(WatchCommand.REMOTE_DATA)
        if (!mainDialWritable || !commands) return false
        return mutex.withLock {
            if (!eligible(target, owner, false) || !ownership.claim(owner)) return@withLock false
            lastFrame = null
            // The tally has its own marker and is put back by the user (Return to time).
            if (owner.base != WatchAction.TALLY_COUNTER) markDisplayPending()
            displayWrite(failed = { writeFailed(target) }) { checkNotNull(writer).showMain(hands) }
        }
    }

    /** A write outside [sync] failed (link lost, status error, timeout): the connection ends as it does there. */
    private fun writeFailed(target: WatchSession) {
        if (session === target) failConnection()
    }

    suspend fun showTemporary(
        index: Int,
        settings: DialSettings,
        owner: WatchAction,
        hands: HandAngles? = null,
    ): Boolean {
        if (!state.value.configuration.temporaryDisplays || !state.value.canSetDials ||
            index !in 0 until state.value.writableFaces || !supports(settings.content, index) ||
            (hands != null && !state.value.canSetWeather)
        ) {
            return false
        }
        return showOverride(Triple(index, settings, owner), if (hands == null) emptyMap() else mapOf(index to hands))
    }

    /** Generic fixed-hand override; slots after the supplied prefix keep their saved content. */
    suspend fun showTemporaryHands(hands: List<HandAngles>, owner: WatchAction): Boolean {
        if (!state.value.configuration.temporaryDisplays || !state.value.canSetWeather || hands.isEmpty() ||
            hands.size > state.value.writableFaces
        ) {
            return false
        }
        return showOverride(
            Triple(0, DialSettings(content = DialContent.WORLD_TIME), owner),
            hands.withIndex().associate { it.index to it.value },
        )
    }

    private suspend fun showOverride(
        wanted: Triple<Int, DialSettings, WatchAction>,
        hands: Map<Int, HandAngles>,
    ): Boolean {
        val target = session ?: return false
        val owner = wanted.third
        var ownedBefore = false
        val claimed = mutex.withLock {
            if (!eligible(target, owner, false)) return@withLock false
            ownedBefore = ownership.owner == owner
            if (!ownership.claim(owner)) return@withLock false
            override = wanted
            temporaryHands = hands
            true
        }
        if (!claimed) return false
        val shown = sync(owner, trigger = DialSyncTrigger.TEMPORARY)
        // A caller told "not shown" (watch busy, face not supported) may not restore. Unless an earlier display of
        // its own is still up, the claim goes back, or the display would stay taken until the connection ends.
        if (!shown && !ownedBefore) mutex.withLock { abandon(target, owner) }
        return shown
    }

    /**
     * Gives up [owner]'s claim without a restore. Whatever it had written stays marked as pending, so a background
     * sync puts the face back once the watch is free.
     */
    private fun abandon(target: WatchSession, owner: WatchAction) {
        if (session !== target || ownership.owner != owner) return
        override = null
        temporaryHands = emptyMap()
        ownership.release(owner)
    }

    /** Acquired only once a temporary result has been written, never for ordinary/tally displays. */
    fun keepTemporaryDisplayAwake(owner: WatchAction, seconds: Int): Boolean =
        ownership.owner == owner && temporaryPower.hold(owner, seconds)

    override suspend fun restore(owner: WatchAction, cleanup: Boolean): Boolean {
        try {
            val target = session ?: return false
            val restoresFace =
                state.value.canSetDials && state.value.configuration.syncPlan(DialSyncTrigger.RESTORE).face
            val prepared = mutex.withLock {
                if (!eligible(target, owner, cleanup)) {
                    // Not possible now (calibration, another mode, disconnecting): the display is not kept taken
                    // for good, and what it shows is put back later.
                    abandon(target, owner)
                    return@withLock false
                }
                override = null
                temporaryHands = emptyMap()
                lastFrame = null
                // Without a face to restore (Off, or nothing saved in Managed) the main dial returns to normal time.
                // A locked main dial is left alone; there is nothing this app may restore there.
                restoresFace || displayWrite(failed = { writeFailed(target) }) {
                    checkNotNull(writer).returnToTime()
                    true
                }
            }
            if (!prepared) return false
            // Keep ownership until the complete saved or return-to face is written, not just main-dial time.
            val restored = !restoresFace || sync(owner, cleanup, DialSyncTrigger.RESTORE)
            if (restored && session === target) {
                ownership.release(owner)
                displayRestored()
            }
            if (!restored && session === target && target.state.value == SessionState.READY) failConnection()
            return restored
        } finally {
            temporaryPower.release(owner)
        }
    }

    private suspend fun sync(
        owner: WatchAction? = null,
        cleanup: Boolean = false,
        trigger: DialSyncTrigger = DialSyncTrigger.BACKGROUND,
    ): Boolean {
        val target = session ?: return false
        if (!eligible(target, owner, cleanup)) return false
        if (host.value.busy && !cleanup) {
            // Another write of this app (vibration test, Sync time, automation Vibrate) only delays an owner's
            // restore: refused, it would end the connection. Everything else comes round again with the next sync.
            if (trigger != DialSyncTrigger.RESTORE || owner == null) return false
            host.first { !it.busy }
            if (!eligible(target, owner, cleanup)) return false
        }
        // Restore only and Off make no background writes at all: no face, clock or time zone.
        if (!state.value.configuration.syncPlan(trigger).face) return false
        // Data is fetched for faces that are written as a whole: none while the watch's layout is unknown.
        val reportedFaces = state.value.configuration.access.writableFaces(state.value.capabilities.faceCount)
        val savedDials = state.value.configuration.writtenDials().take(reportedFaces)
        val wantedDials = savedDials + listOfNotNull(override?.second)
        // A restore writes what is cached: hands shown for a notification do not stay until a slow network answers.
        // The next background sync fetches what is due.
        val refresh = !cleanup && trigger != DialSyncTrigger.RESTORE
        if (refresh && wantedDials.any { dialFeature(it.content).usesWeather }) {
            // Network requests do not hold the display lock or block unrelated phone actions.
            refreshWeather(target, withAirQuality = wantedDials.any { it.content == DialContent.AIR_QUALITY })
        }
        if (refresh && wantedDials.any { it.content == DialContent.NEXT_EVENT }) {
            calendar.refresh(Instant.now().epochSecond)
        }
        val haEntities = wantedDials
            .filter {
                dialFeature(it.content).usesHomeAssistant && it.haEntity.isNotBlank()
            }.map { it.haEntity }.toSet()
        if (refresh && haEntities.isNotEmpty()) refreshHomeAssistant(haEntities)
        return mutex.withLock {
            if (!eligible(target, owner, cleanup)) return@withLock false
            val saved = state.value.configuration
            val plan = saved.syncPlan(trigger)
            if (!plan.face) return@withLock false
            val face = saved.copy(dials = saved.writtenDials())
            val temporary = override
            val configuration = if (temporary != null) {
                if (owner != temporary.third) return@withLock false
                face.copy(dials = face.dials.toMutableList().apply { this[temporary.first] = temporary.second })
            } else {
                face
            }
            // Saved while the watch was away, or no longer fitting it (world-time zones after leaving the home zone).
            val faceSupported = supported(configuration)
            mutableState.value = state.value.copy(busy = true)
            try {
                val count = configuration.access.writableFaces(state.value.capabilities.faceCount)
                val selected = configuration.dials.take(count)
                if (!eligible(target, owner, cleanup)) return@withLock false
                val now = Instant.now()
                val baseZone = if (configuration.followPhone) {
                    ZoneId.systemDefault()
                } else {
                    ZoneId.of(
                        configuration.timeZone,
                    )
                }
                val time = now.atZone(baseZone)
                val signature = "${baseZone.id}/${time.offset.totalSeconds}"
                val writer = checkNotNull(writer)
                // A restore in Restore only always sets the time: another app may have changed it meanwhile.
                val clockDue = trigger == DialSyncTrigger.RESTORE || now.epochSecond - lastClockWrite !in 0..3599 ||
                    signature != clockSignature || lastClockWrite == 0L
                if (plan.clock && clockDue && state.value.canSetClock) {
                    val fields = DialClock.fields(now, baseZone, state.value.capabilities.utcOffset)
                    writer.clock(fields, state.value.capabilities.utcOffset)
                    lastClockWrite = now.epochSecond
                    clockSignature = signature
                }
                if (!eligible(target, owner, cleanup)) return@withLock false
                if (!faceSupported) {
                    mutableState.value = state.value.copy(message = R.string.dial_unsupported_selection)
                    // The clock above does not depend on the face. A restore must still end the display, so the
                    // main dial returns to normal time, as it does without a saved face.
                    if (trigger != DialSyncTrigger.RESTORE) return@withLock false
                    writer.returnToTime()
                    displayRestored()
                    return@withLock true
                }
                if (!state.value.canSetDials) {
                    if (!plan.clock) return@withLock false
                    mutableState.value = state.value.copy(
                        previews = listOf(time.toLocalTime().withSecond(0).withNano(0).toString()),
                        message = R.string.dial_clock_only,
                    )
                    return@withLock true
                }
                val previews = mutableListOf<String>()
                val hands = MutableList(count) { HandAngles(0, 0) }
                var timezone: Pair<Int, Int>? = null
                var remote = false
                val batteryPercent = if (selected.any {
                        dialFeature(it.content).usesPhoneBattery
                    }
                ) {
                    phoneBattery.percent()
                } else {
                    null
                }
                val shownContent = selected.map { it.content }.toSet()
                val alarmSeconds = if (DialContent.NEXT_ALARM in shownContent) nextAlarmSeconds() else null
                val eventSeconds = if (DialContent.NEXT_EVENT in shownContent) calendar.next(now.epochSecond) else null
                val modes = selected.mapIndexed { index, dial ->
                    val feature = dialFeature(dial.content)
                    val fixedHands = temporaryHands[index].takeIf { temporary != null }
                    if (fixedHands != null) {
                        remote = true
                        hands[index] = fixedHands
                        previews += context.getString(R.string.dial_sent)
                        REMOTE_MODES[index]
                    } else if (feature.requirement == DialRequirement.CLOCK) {
                        previews += time.toLocalTime().withSecond(0).withNano(0).toString()
                        5
                    } else if (feature.nativeMode != null) {
                        previews += dialPreview(context, dial, DialInput(), null)
                        checkNotNull(feature.nativeMode)
                    } else if (feature.requirement == DialRequirement.WORLD_TIME && !state.value.canSetWeather) {
                        val world = now.atZone(worldZone(dial))
                        timezone = forwardTimeDifference(time.hour * 60 + time.minute, world.hour * 60 + world.minute)
                        previews += "${world.toLocalTime().withSecond(0).withNano(0)} · ${world.zone.id}"
                        1
                    } else {
                        val input = input(
                            dial,
                            now,
                            batteryPercent,
                            alarmSeconds,
                            eventSeconds,
                            now.atZone(DialClock.watchZone(configuration)).toLocalDate(),
                        ).copy(
                            uvScale = uvDialScale(state.value.capabilities, index),
                            twentyFourHourOnly = index in state.value.capabilities.twentyFourHourDials,
                        )
                        // A face that only offers 0–24 always shows world time 24-hour.
                        val effective = if (index in state.value.capabilities.twentyFourHourDials) {
                            dial.copy(twentyFourHour = true)
                        } else {
                            dial
                        }
                        val angles = feature.render(effective, input)
                        if (angles == null) {
                            // Never turn unavailable/stale data into a real-looking zero. Fall back to time on this dial.
                            previews += context.getString(R.string.dial_data_unavailable)
                            5
                        } else {
                            remote = true
                            hands[index] = angles
                            previews +=
                                dialPreview(
                                    context,
                                    dial,
                                    input,
                                    state.value.weather?.nextSun(now.epochSecond)?.sunrise,
                                )
                            REMOTE_MODES[index]
                        }
                    }
                }
                if (!eligible(target, owner, cleanup)) return@withLock false
                val lastRemote = modes.indexOfLast { it in REMOTE_MODES }
                val frame = DialFrame(modes, hands.take(lastRemote + 1).takeIf { remote }, timezone)
                if (modes.isNotEmpty() && (frame != lastFrame || remote)) {
                    // Remote values are refreshed well within their validity on the watch (REMOTE_DATA_MINUTES),
                    // even when unchanged.
                    if (temporary != null) markDisplayPending()
                    writer.show(frame.modes, frame.hands, frame.timezone)
                    lastFrame = frame
                }
                // The preview works out clock-driven faces itself; only remote data and fixed hands are kept as hands.
                val shownModes = modes.mapIndexed { index, mode ->
                    val fixed = temporary != null && index in temporaryHands
                    val clockDriven = dialFeature(selected[index].content).requirement == DialRequirement.WORLD_TIME
                    if (mode in REMOTE_MODES && clockDriven && !fixed) DialWriter.NATIVE_WORLD_TIME_MODE else mode
                }
                mutableState.value = state.value.copy(
                    shown = state.value.shown.copy(
                        modes = shownModes,
                        hands = shownModes.indices.map { i ->
                            if (shownModes[i] in REMOTE_MODES) hands.getOrNull(i) else null
                        },
                        dials = if (temporary != null) selected else emptyList(),
                    ),
                    previews = previews,
                    message = when {
                        // Only weather dials: Next alarm or event without one also falls back to the time.
                        selected.zip(previews).any { (dial, preview) ->
                            dialFeature(dial.content).usesWeather &&
                                preview == context.getString(R.string.dial_data_unavailable)
                        } ->
                            R.string.dial_weather_missing

                        !state.value.canSetDials -> R.string.dial_clock_only

                        else -> R.string.dial_sent
                    },
                )
                showingTemporary = temporary != null
                if (!showingTemporary) storeShown()
                // The complete saved or return-to face is on the watch again.
                if (temporary == null) displayRestored()
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failConnection()
                mutableState.value = state.value.copy(message = R.string.dial_send_failed)
                false
            } finally {
                mutableState.value = state.value.copy(busy = false)
            }
        }
    }

    private suspend fun refreshWeather(target: WatchSession, withAirQuality: Boolean) {
        val location = state.value.location ?: return
        val now = Instant.now().epochSecond
        val current = state.value.weather
        if (current?.fresh(now) == true) {
            // Fetched before an air quality dial was chosen, or that service failed: add only the air quality.
            if (withAirQuality && current.airQuality.isNullOrEmpty() && now - lastAirAttempt !in 0..299) {
                lastAirAttempt = now
                val air = weatherService.airQuality(location)
                if (target === session && location == state.value.location && state.value.weather === current) {
                    mutableState.value = state.value.copy(weather = current.copy(airQuality = air))
                }
            }
            return
        }
        if (now - lastWeatherAttempt in 0..299) return
        lastWeatherAttempt = now
        if (withAirQuality) lastAirAttempt = now
        try {
            val weather = weatherService.fetch(location, withAirQuality)
            if (target === session && location == state.value.location) {
                mutableState.value = state.value.copy(weather = weather)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Provider/network errors are not Bluetooth failures. Missing data falls back to normal time.
            mutableState.value = state.value.copy(message = R.string.dial_weather_failed)
        }
    }

    // Home Assistant states for HA dials, refreshed at most once a minute.
    private val homeAssistant = io.github.jonassjoh.kronaby.android.ha.HomeAssistant(context)
    private var haValues: Map<String, Double> = emptyMap()
    private var lastHaFetch = 0L

    private suspend fun refreshHomeAssistant(entities: Set<String>) {
        val now = Instant.now().epochSecond
        if (!homeAssistant.configured || now - lastHaFetch in 0..HA_REFRESH_SECONDS) return
        lastHaFetch = now
        // One request per sensor; side by side they take as long as the slowest one instead of all of them in a row.
        haValues = coroutineScope {
            entities.map { entity -> async { homeAssistant.numericState(entity)?.let { entity to it } } }.awaitAll()
        }.filterNotNull().toMap()
    }

    private fun worldZone(settings: DialSettings): ZoneId = DialClock.worldZone(settings)

    private fun input(
        settings: DialSettings,
        now: Instant,
        batteryPercent: Double?,
        alarmSeconds: Long?,
        eventSeconds: Long?,
        // The date the watch's own clock shows: in another zone when this app sets the clock to a chosen one.
        watchDate: LocalDate,
    ): DialInput {
        val world = now.atZone(worldZone(settings))
        val local = now.atZone(ZoneId.systemDefault())
        val weather = state.value.weather?.takeIf { it.fresh(now.epochSecond) }
        val hour = weather?.hour(now.epochSecond)
        val locationZone = state.value.location?.zone?.let(ZoneId::of) ?: ZoneId.systemDefault()
        val end = now.atZone(locationZone).toLocalDate().plusDays(1).atStartOfDay(locationZone).toEpochSecond()
        val sun = weather?.nextSun(now.epochSecond)?.let { Instant.ofEpochSecond(it.epochSeconds).atZone(locationZone) }
        val (dayOfMonth, weekday) = DialClock.dateAndWeekday(watchDate, phoneLocale())
        return DialInput(
            world.hour,
            world.minute,
            hour?.temperature,
            hour?.apparent,
            weather?.rain(now.epochSecond, end, settings.rainPeriod),
            sun?.hour,
            sun?.minute,
            batteryPercent,
            weather?.uv(now.epochSecond, now.atZone(locationZone).toLocalDate().toEpochDay(), settings.uvPeriod),
            homeAssistant = haValues,
            dayPercent = dayProgressPercent(local.hour * 60 + local.minute),
            yearPercent = yearProgressPercent(
                local.dayOfYear,
                local.toLocalDate().lengthOfYear(),
                local.hour * 60 + local.minute,
            ),
            moonPercent = moonCyclePercent(now.epochSecond),
            humidityPercent = hour?.humidity,
            windKmh = hour?.windKmh,
            airQualityIndex = weather?.airQuality(now.epochSecond),
            alarmMinuteOfDay = minuteOfDayWithinADay(alarmSeconds, now),
            eventMinuteOfDay = minuteOfDayWithinADay(eventSeconds, now),
            dayOfMonth = dayOfMonth,
            weekdayNumber = weekday,
        )
    }

    /**
     * The phone's own locale, with its region and first day of the week. `Locale.getDefault()` is the language
     * chosen for this app instead once one is set (Android 13+), and that carries no region.
     */
    private fun phoneLocale(): Locale {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return Locale.getDefault()
        val locales = context.getSystemService(LocaleManager::class.java)?.systemLocales
        return locales?.takeIf { !it.isEmpty }?.get(0) ?: Locale.getDefault()
    }

    private fun nextAlarmSeconds(): Long? =
        context.getSystemService(android.app.AlarmManager::class.java)?.nextAlarmClock?.triggerTime?.div(1000)

    /** The phone-local minute of the day of a moment in the next 24 hours; anything else is not shown. */
    private fun minuteOfDayWithinADay(epochSeconds: Long?, now: Instant): Int? {
        if (epochSeconds == null || epochSeconds - now.epochSecond !in 0 until SECONDS_PER_DAY) return null
        val local = Instant.ofEpochSecond(epochSeconds).atZone(ZoneId.systemDefault())
        return local.hour * 60 + local.minute
    }

    private companion object {
        const val SECONDS_PER_DAY = 86_400L
        const val HA_REFRESH_SECONDS = 59L
        const val SHOWN_STORE_SECONDS = 600L
        val REMOTE_MODES = listOf(3, 10, 36)
    }
}

private data class DialFrame(val modes: List<Int>, val hands: List<HandAngles>?, val timezone: Pair<Int, Int>?)
