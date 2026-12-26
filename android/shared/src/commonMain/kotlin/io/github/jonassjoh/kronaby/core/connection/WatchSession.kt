package io.github.jonassjoh.kronaby.core.connection

import io.github.jonassjoh.kronaby.core.compatibility.CompatibilityReport
import io.github.jonassjoh.kronaby.core.compatibility.IdentificationStatus
import io.github.jonassjoh.kronaby.core.compatibility.WatchCompatibility
import io.github.jonassjoh.kronaby.core.compatibility.WatchIdentification
import io.github.jonassjoh.kronaby.core.compatibility.WatchProfile
import io.github.jonassjoh.kronaby.core.dial.DialCapabilities
import io.github.jonassjoh.kronaby.core.protocol.MessagePack
import io.github.jonassjoh.kronaby.core.protocol.WatchBattery
import io.github.jonassjoh.kronaby.core.protocol.WatchButtonEvent
import io.github.jonassjoh.kronaby.core.protocol.WatchCommand
import io.github.jonassjoh.kronaby.core.protocol.WatchProtocol
import io.github.jonassjoh.kronaby.core.protocol.toHex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

enum class SessionState { DISCONNECTED, CONNECTING, DISCOVERING_COMMANDS, READING_IDENTIFICATION, READY }

class WatchSession(
    private val transport: WatchTransport,
    private val log: (String) -> Unit,
    private val metadataCache: WatchMetadataCache?,
    private val deviceKey: String?,
) : WatchQueryClient {
    constructor(transport: WatchTransport, log: (String) -> Unit) : this(transport, log, null, null)

    private val queue = Mutex()
    private val mutableState = MutableStateFlow(SessionState.DISCONNECTED)
    val state = mutableState.asStateFlow()
    var commands: Map<Int, String> = emptyMap()
        private set
    var compatibility: CompatibilityReport? = null
        private set
    var usedCachedCommands = false
        private set
    var dialCapabilities = DialCapabilities()
        private set

    /** `cap` field 27, the watch can vibrate by itself when the phone connection is lost. */
    var disconnectAlertSupported = false
        private set
    private var buildInformationFields: Map<Long, String>? = null
    var onButtonEvent: ((WatchButtonEvent) -> Unit)? = null
    var battery = WatchBattery()
        private set
    var onBatteryChanged: ((WatchBattery) -> Unit)? = null

    /** The watch's alarm lifecycle ({alarm: N}): 0 ringing, 2/5 timed out, 3 snoozed, 4 stopped. */
    var onAlarmEvent: ((Int) -> Unit)? = null

    /** The step count the watch reports by itself while it is moved ({steps_now: [count, …]}). */
    var onStepsEvent: ((Long) -> Unit)? = null

    suspend fun connect() = queue.withLock {
        check(state.value == SessionState.DISCONNECTED) { "Disconnect before connecting again" }
        try {
            mutableState.value = SessionState.CONNECTING
            transport.connect()
            val cacheKey = metadataKey()
            val cached = cacheKey?.let { key ->
                cacheOperation { metadataCache?.load(key)?.validated() }
            }
            mutableState.value = SessionState.DISCOVERING_COMMANDS
            usedCachedCommands = cached != null
            commands = cached?.commands?.toMap() ?: discoverCommands()
            replayEarlyEvents()
            buildInformationFields = cached?.buildInformationFields?.toMap()
            log(
                if (usedCachedCommands) {
                    "Using cached command map for this watch, model and firmware"
                } else {
                    "Command map read from watch"
                },
            )
            // A cached map is the one already logged when it was read; the diagnostics export appends it anyway.
            if (!usedCachedCommands) CommandDiagnostics.lines(commands).forEach(log)
            val identification = cached?.identification?.also {
                log("Using cached watch identification for this watch, model and firmware; ${it.status}")
            } ?: run {
                mutableState.value = SessionState.READING_IDENTIFICATION
                identifyWatch()
            }
            compatibility = WatchCompatibility.assess(commands.values, transport.deviceInformation, identification)
            val capabilitiesId = commandId(WatchCommand.CAPABILITIES)
            dialCapabilities = if (capabilitiesId != null) {
                val bytes = readInformation(WatchCommand.CAPABILITIES, capabilitiesId)
                val fallback = DialCapabilities.forModel(transport.deviceInformation.model)
                try {
                    val trailing = MessagePack.decodeLenient(bytes).second
                    if (trailing > 0) log("cap reply has $trailing trailing bytes (firmware quirk); ignored")
                    val fields = WatchProtocol.informationResponse(capabilitiesId, bytes, lenient = true)
                    // cap holds layout and feature flags only (no serials), so the decoded fields are logged.
                    log("cap fields: $fields")
                    disconnectAlertSupported = fields[DISCONNECT_ALERT_FIELD] == true
                    val parsed = DialCapabilities.parse(fields).takeIf { it.faceCount > 0 || fallback == null } ?: run {
                        log("cap reports no dials; using the known layout for this model")
                        checkNotNull(fallback)
                    }
                    // The Apex leaves the remote-data flag unset although the official app drives its hands that way.
                    if (fallback?.remoteDataFix == true && !parsed.remoteDataFix) {
                        log("Remote hand data enabled for this model")
                        parsed.copy(remoteDataFix = true)
                    } else {
                        parsed
                    }
                } catch (error: IllegalArgumentException) {
                    log("Invalid optional dial capabilities (${error.message}); cap raw: ${bytes.toHex()}")
                    fallback?.also { log("Using the known dial layout for this model") } ?: DialCapabilities()
                } catch (error: IllegalStateException) {
                    log("Invalid optional dial capabilities (${error.message}); cap raw: ${bytes.toHex()}")
                    fallback?.also { log("Using the known dial layout for this model") } ?: DialCapabilities()
                }
            } else {
                // Official legacy constructor mapping, independent of the marketing/model name.
                // BT003 (Apex): main dial, right subdial 0-100 (face 1), left subdial weekdays (face 2),
                // per victorcrimea/kronaby (Apex 43 mm, firmware 20180911.01.03) and the printed dial.
                when (identification.deviceType) {
                    1 -> DialCapabilities(faceCount = 2, hundredScaleDials = setOf(1))

                    2 -> DialCapabilities(faceCount = 1)

                    3 -> DialCapabilities(
                        faceCount = 3,
                        hundredScaleDials = setOf(1),
                        weekdayScaleDials = setOf(2),
                        handCounts = listOf(2, 1, 1),
                    )

                    else -> DialCapabilities()
                }
            }
            if (capabilitiesId != null && dialCapabilities.faceCount > 0) {
                compatibility = compatibility?.copy(profile = WatchProfile.CAPABILITIES_DIALS_READ)
            }
            check(transport.isConnected) { "Disconnected during initialization" }
            if (cacheKey != null) {
                cacheOperation {
                    val reusableIdentity = identification.takeIf {
                        it.status == IdentificationStatus.REPORTED || it.status == IdentificationStatus.PARTIAL
                    }
                    metadataCache?.save(
                        cacheKey,
                        CachedWatchMetadata(commands, buildInformationFields, reusableIdentity).validated(),
                    )
                }
            }
            check(transport.isConnected) { "Disconnected while saving metadata" }
            mutableState.value = SessionState.READY
            log(
                "Protocol ready: ${commands.size} commands; profile=${compatibility?.profile}; physical support unverified",
            )
        } catch (error: Throwable) {
            disconnect()
            throw error
        }
    }

    // Not withTimeout: the caller takes its CancellationException for a cancelled attempt and reports nothing.
    private suspend fun discoverCommands(): Map<Int, String> = withTimeoutOrNull(COMMAND_MAP_TIMEOUT_MILLIS) {
        val result = linkedMapOf<Int, String>()
        for (page in 0 until WatchProtocol.COMMAND_MAP_PAGE_LIMIT) {
            val request = WatchProtocol.mapRequest(page)
            log("TX map_cmd page $page: ${request.toHex()}")
            val response = readOnlyQuery("map_cmd page $page", request)
            log("RX map_cmd page $page: ${response.toHex()}")
            val entries = WatchProtocol.commandPage(response)
            var added = 0
            for ((id, name) in entries) {
                require(result[id] == null || result[id] == name) { "Conflicting command IDs" }
                require(result.none { it.key != id && it.value == name }) { "Duplicate command names" }
                if (id !in result) added++
                result[id] = name
            }

            if (added == 0) {
                require(result.isNotEmpty()) { "Watch returned an empty command map" }
                return@withTimeoutOrNull result.toMap()
            }
        }
        error("Command map did not terminate after ${WatchProtocol.COMMAND_MAP_PAGE_LIMIT} pages")
    } ?: error("Command map not read within ${COMMAND_MAP_TIMEOUT_MILLIS / 1000} s")

    override fun hasCommand(command: WatchCommand): Boolean = commands.containsValue(command.wireName)

    private fun metadataKey(): WatchMetadataKey? {
        if (metadataCache == null || deviceKey.isNullOrBlank()) return null
        val information = transport.deviceInformation
        val model = information.model?.takeIf { it.isNotBlank() }
        val firmware = information.firmware?.takeIf { it.isNotBlank() }
        if (model == null || firmware == null) {
            log("Metadata cache bypassed: freshly read model or firmware is unavailable")
            return null
        }
        return WatchMetadataKey(deviceKey, model, firmware)
    }

    private suspend fun <T> cacheOperation(action: suspend () -> T): T? = try {
        action()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        log("Metadata cache unavailable or invalid; live discovery remains available")
        null
    }

    private suspend fun identifyWatch(): WatchIdentification {
        val statusId = commandId(WatchCommand.STATUS_BUILDINFO)
        val fieldsId = commandId(WatchCommand.MAP_BUILDINFO)
        if (statusId == null || fieldsId == null) {
            log("Identification unavailable: build information commands are missing")
            return WatchIdentification()
        }

        // Transport failures remain fatal; only invalid optional response data degrades to unknown identity.
        val statusBytes = readInformation(WatchCommand.STATUS_BUILDINFO, statusId)
        val cachedFields = buildInformationFields
        val fieldsBytes = if (cachedFields == null) readInformation(WatchCommand.MAP_BUILDINFO, fieldsId) else null
        return try {
            val values = WatchProtocol.informationResponse(statusId, statusBytes)
            val fields = cachedFields ?: WatchCompatibility.fieldNames(
                WatchProtocol.informationResponse(fieldsId, checkNotNull(fieldsBytes)),
            )
            buildInformationFields = fields
            val fieldSource = if (cachedFields == null) "watch" else "cache"
            log("Build information field map source: $fieldSource")
            val labels = fields.entries.joinToString { (id, name) ->
                "$id=${name.filter { it.isLetterOrDigit() || it == '_' }.take(64)}"
            }
            log("Build information field names: $labels; returned status field IDs: ${values.keys.sorted()}")
            WatchCompatibility.identify(fields, values).also {
                log("Reported identity: device_type=${it.deviceType}; target_id=${it.firmwareVariant}; ${it.status}")
            }
        } catch (_: IllegalArgumentException) {
            invalidIdentification()
        } catch (_: IllegalStateException) {
            invalidIdentification()
        }
    }

    private fun invalidIdentification(): WatchIdentification {
        log("Invalid optional build information response; identity remains unknown")
        return WatchIdentification(status = IdentificationStatus.INVALID_RESPONSE)
    }

    private suspend fun readInformation(command: WatchCommand, id: Int): ByteArray {
        val request = WatchProtocol.informationRequest(id)
        log("TX ${command.wireName} (information read): ${request.toHex()}")
        return readOnlyQuery(command.wireName, request).also {
            // Build information may include serial numbers; do not export the raw response.
            log("RX ${command.wireName}: ${it.size} bytes; raw identity fields omitted")
        }
    }

    /**
     * Write a request that changes nothing on the watch and read its response, retrying when the radio reports an
     * error status. The official app often stays connected and shares the link, which can interrupt long reads.
     */
    private suspend fun readOnlyQuery(name: String, request: ByteArray): ByteArray {
        var attempt = 1
        while (true) {
            try {
                transport.writeCommand(request)
                return transport.readCommand()
            } catch (error: GattStatusException) {
                if (attempt >= READ_ONLY_QUERY_ATTEMPTS || !transport.isConnected) throw error
                log("$name interrupted (${error.message}); retrying")
                delay(READ_ONLY_QUERY_RETRY_MILLIS * attempt)
                attempt++
            }
        }
    }

    private fun commandId(command: WatchCommand): Int? = commands.entries.singleOrNull {
        it.value == command.wireName
    }?.key

    suspend fun vibrate() = send(WatchCommand.VIBRATOR_START, WatchProtocol::vibration)

    suspend fun stopVibration() = send(WatchCommand.VIBRATOR_END, WatchProtocol::stopVibration)

    override suspend fun send(command: WatchCommand, encode: (Int) -> ByteArray) = queued(command) {
        check(state.value == SessionState.READY && transport.isConnected) { "Watch is not ready" }
        val name = command.wireName
        val id = commandId(command) ?: error("Command unavailable: $name")
        val request = encode(id)
        if (command == WatchCommand.STEPS_TARGET) {
            log("TX $name: payload omitted")
        } else {
            log("TX $name: ${request.toHex()}")
        }
        transport.writeCommand(request)
        log("GATT write completed for $name; physical effect has not been confirmed")
    }

    override suspend fun <T> query(
        command: WatchCommand,
        encode: (Int) -> ByteArray,
        decode: (Int, ByteArray) -> T,
    ): T = queued(command) {
        check(state.value == SessionState.READY && transport.isConnected) { "Watch is not ready" }
        val id = commandId(command) ?: error("Command unavailable: ${command.wireName}")
        val request = encode(id)
        log("TX ${command.wireName} (query); payload omitted")
        transport.writeCommand(request)
        val response = transport.readCommand()
        // Activity and future personal data must not enter exported diagnostics.
        log("RX ${command.wireName}: ${response.size} bytes; payload omitted")
        decode(id, response)
    }

    /**
     * One command at a time. The transport closes the link by itself when an operation times out or is cancelled half
     * way, and a caller may ignore that error: the session ends here instead of staying ready over a closed link.
     */
    private suspend inline fun <T> queued(command: WatchCommand, operation: () -> T): T = queue.withLock {
        try {
            operation()
        } catch (error: Throwable) {
            if (!closing && !transport.isConnected && state.value != SessionState.DISCONNECTED) {
                log("Link closed during ${command.wireName}; session ended")
                disconnect()
            }
            throw error
        }
    }

    // The Apex reports its battery level ({error: 22}) once, right after connecting and before the command map is
    // known. Keep such early events and evaluate them once IDs can be resolved.
    private val earlyEvents = mutableListOf<Map<*, *>>()

    private fun replayEarlyEvents() {
        val pending = earlyEvents.toList()
        earlyEvents.clear()
        pending.forEach(::updateBattery)
    }

    private fun updateBattery(envelope: Map<*, *>?) {
        for (command in listOf(WatchCommand.BATTERY, WatchCommand.ERROR)) {
            val id = commandId(command)?.toLong() ?: continue
            if (envelope?.containsKey(id) == true) {
                val updated = battery.updated(command, envelope[id])
                if (updated != battery) {
                    battery = updated
                    onBatteryChanged?.invoke(updated)
                }
            }
        }
    }

    fun onEvent(bytes: ByteArray) {
        val decodedEvent = runCatching { MessagePack.decode(bytes) }
        // A step count is activity data and stays out of the diagnostics; the event itself is still listed.
        val carriesSteps = commandId(WatchCommand.STEPS_NOW)?.toLong()?.let { stepsId ->
            (decodedEvent.getOrNull() as? Map<*, *>)?.containsKey(stepsId)
        } == true
        if (carriesSteps) {
            log("RX event: ${WatchCommand.STEPS_NOW.wireName}, ${bytes.size} bytes; payload omitted")
        } else {
            log("RX event: ${bytes.toHex()}")
        }
        decodedEvent.fold(
            onSuccess = { event ->
                val envelope = event as? Map<*, *>
                if (commands.isEmpty() && envelope != null && earlyEvents.size < MAX_EARLY_EVENTS) {
                    earlyEvents += envelope
                }
                for (command in listOf(WatchCommand.BATTERY, WatchCommand.ERROR)) {
                    val id = commandId(command)?.toLong() ?: continue
                    if (envelope?.containsKey(id) == true) {
                        val updated = battery.updated(command, envelope[id])
                        if (updated != battery) {
                            battery = updated
                            onBatteryChanged?.invoke(updated)
                        }
                    }
                }
                commandId(WatchCommand.ALARMS)?.toLong()?.let { alarmId ->
                    (envelope?.get(alarmId) as? Long)?.let { onAlarmEvent?.invoke(it.toInt()) }
                }
                commandId(WatchCommand.STEPS_NOW)?.toLong()?.let { stepsId ->
                    ((envelope?.get(stepsId) as? List<*>)?.firstOrNull() as? Long)?.let { onStepsEvent?.invoke(it) }
                }
                val buttonId = commands.entries.firstOrNull { it.value == WatchCommand.BUTTON.wireName }?.key?.toLong()
                val button = (event as? Map<*, *>)?.get(buttonId)
                if (button == null) {
                    if (!carriesSteps) log("Event: $event")
                } else {
                    runCatching { WatchButtonEvent.decode(button) }.fold(
                        onSuccess = { decoded ->
                            transport.boost()
                            log(
                                "Button event: button=${decoded.button ?: "UNKNOWN"} (${decoded.buttonId}), " +
                                    "gesture=${decoded.gesture ?: "UNKNOWN"} (${decoded.gestureId})",
                            )
                            onButtonEvent?.invoke(decoded)
                        },
                        onFailure = { log("Invalid button event; raw payload retained above") },
                    )
                }
            },
            onFailure = { log("Event decoding unavailable: ${it.message}") },
        )
    }

    // Closing the transport fails a command still under way. That is this cleanup, not a link that closed by itself.
    private var closing = false

    fun disconnect() {
        closing = true
        try {
            transport.close()
        } finally {
            closing = false
        }
        battery = WatchBattery()
        onBatteryChanged?.invoke(battery)
        commands = emptyMap()
        earlyEvents.clear()
        compatibility = null
        dialCapabilities = DialCapabilities()
        disconnectAlertSupported = false
        usedCachedCommands = false
        buildInformationFields = null
        mutableState.value = SessionState.DISCONNECTED
    }

    private companion object {
        const val MAX_EARLY_EVENTS = 8
        const val DISCONNECT_ALERT_FIELD = 27L

        // Diagnostic timeout policy, not a firmware-defined duration.
        const val COMMAND_MAP_TIMEOUT_MILLIS = 120_000L
        const val READ_ONLY_QUERY_ATTEMPTS = 3
        const val READ_ONLY_QUERY_RETRY_MILLIS = 300L
    }
}
