package io.github.jonassjoh.kronaby.android.modules.transit

import android.content.Context
import android.util.AtomicFile
import io.github.jonassjoh.kronaby.android.net.SharedHttp
import io.github.jonassjoh.kronaby.core.actions.TransitDeparture
import io.github.jonassjoh.kronaby.core.actions.TransitMode
import io.github.jonassjoh.kronaby.core.actions.TransitRoute
import io.github.jonassjoh.kronaby.core.actions.TransitService
import io.github.jonassjoh.kronaby.core.actions.TransitStop
import io.github.jonassjoh.kronaby.core.actions.upcomingDepartures
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException

/** SL product codes belong to this provider, not the portable transit model. */
private val TransitMode.slClass: Int get() = when (this) {
    TransitMode.TRAIN -> 0
    TransitMode.METRO -> 2
    TransitMode.TRAM -> 4
    TransitMode.BUS -> 5
    TransitMode.FERRY -> 9
    TransitMode.ON_DEMAND -> 10
    TransitMode.NATIONAL_TRAIN -> 14
    TransitMode.ACCESSIBLE_BUS -> 19
}

/** Keyless public SL APIs. Only the station catalogue is cached; departures are always requested on demand. */
class SlTransitService(context: Context) : TransitService {
    private val file = AtomicFile(File(context.filesDir, "sl-sites-v1.json"))
    private val mutex = Mutex()
    private var cached: List<TransitStop>? = null

    override suspend fun stops(refresh: Boolean): List<TransitStop> = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (!refresh) {
                cached?.let { return@withLock it }
                val saved = runCatching { file.openRead().use { parseStops(it.readBytes().toString(Charsets.UTF_8)) } }
                    .getOrNull()
                if (!saved.isNullOrEmpty()) {
                    cached = saved
                    return@withLock saved
                }
            }
            val response = transitGet("https://transport.integration.sl.se/v1/sites?expand=true")
            val stops = parseStops(response)
            require(stops.isNotEmpty()) { "Empty station catalogue" }
            val output = file.startWrite()
            try {
                output.write(response.toByteArray(Charsets.UTF_8))
                file.finishWrite(output)
            } catch (failure: Exception) {
                file.failWrite(output)
                throw failure
            }
            cached = stops
            stops
        }
    }

    override suspend fun departures(route: TransitRoute, nowSeconds: Long): List<TransitDeparture> =
        withContext(Dispatchers.IO) {
            val parameters = linkedMapOf(
                "type_origin" to "any",
                "type_destination" to "any",
                "name_origin" to route.origin.id,
                "name_destination" to route.destination.id,
                "calc_number_of_trips" to "3",
                "calc_one_direction" to "true",
                "language" to "en",
                "gen_c" to "false",
            )
            TransitMode.entries.forEach { parameters["incl_mot_${it.slClass}"] = (it in route.modes).toString() }
            val query = parameters.entries.joinToString("&") { (key, value) ->
                "$key=${URLEncoder.encode(value, "UTF-8")}"
            }
            parseDepartures(
                JSONObject(transitGet("https://journeyplanner.integration.sl.se/v2/trips?$query")),
                route,
                nowSeconds,
            )
        }

    override suspend fun searchStops(query: String): List<TransitStop> = withContext(Dispatchers.IO) {
        val name = URLEncoder.encode(query, "UTF-8")
        val response = JSONObject(
            transitGet(
                "https://journeyplanner.integration.sl.se/v2/stop-finder?name_sf=$name&any_obj_filter_sf=2&type_sf=any",
            ),
        )
        val locations = response.optJSONArray("locations") ?: error("No station search results")
        (0 until locations.length()).mapNotNull { index ->
            val row = locations.optJSONObject(index) ?: return@mapNotNull null
            if (row.optString("type") != "stop") return@mapNotNull null
            runCatching {
                TransitStop(
                    row.getString("id"),
                    row.optString("disassembledName").ifBlank { row.getString("name") },
                    row.optJSONObject("parent")?.optString("name").orEmpty().ifBlank {
                        row.optJSONObject("properties")?.optString("mainLocality").orEmpty()
                    },
                )
            }.getOrNull()
        }.distinctBy { it.id }.sortedBy { it.displayName.lowercase() }
    }

    private fun parseStops(text: String): List<TransitStop> {
        val rows = JSONArray(text)
        require(rows.length() in 1..30_000)
        return (0 until rows.length()).mapNotNull { index ->
            runCatching {
                val row = rows.getJSONObject(index)
                // Preserve the provider's global ID as a decimal string, not a rounded JSON double.
                TransitStop(row.getString("gid"), row.getString("name"))
            }.getOrNull()
        }.distinctBy { it.id }.sortedBy { it.name.lowercase() }
    }

    private fun parseDepartures(response: JSONObject, route: TransitRoute, now: Long): List<TransitDeparture> {
        val messages = response.optJSONArray("systemMessages")
        if (messages != null && (0 until messages.length()).any {
                messages.optJSONObject(it)?.optInt("code") == -9999
            }
        ) {
            return emptyList()
        }
        val journeys = response.optJSONArray("journeys") ?: error("No journey data")
        val departures = (0 until journeys.length()).mapNotNull { index ->
            val journey = journeys.getJSONObject(index)
            if (cancelled(journey)) return@mapNotNull null
            val legs = journey.optJSONArray("legs") ?: return@mapNotNull null
            val transit = (0 until legs.length()).map(legs::getJSONObject).filter { leg ->
                leg.optJSONObject("transportation")?.optJSONObject("product")?.optInt("class", -1) in
                    TransitMode.entries.map { it.slClass }
            }
            if (transit.isEmpty() || transit.any { leg ->
                    cancelled(leg) || cancelled(leg.optJSONObject("origin")) ||
                        cancelled(leg.optJSONObject("destination")) ||
                        leg.getJSONObject("transportation").getJSONObject("product").getInt("class") !in
                        route.modes.map { it.slClass }
                }
            ) {
                return@mapNotNull null
            }
            val leg = transit.first()
            val origin = leg.getJSONObject("origin")
            val estimated = origin.optString("departureTimeEstimated").takeIf {
                runCatching { Instant.parse(it) }.isSuccess
            }
            val planned = origin.optString("departureTimePlanned")
            val time = runCatching { Instant.parse(estimated ?: planned).epochSecond }.getOrNull()
                ?: return@mapNotNull null
            TransitDeparture(
                time,
                estimated != null,
                leg.getJSONObject("transportation").optString("disassembledName"),
                origin.optString("name"),
                delaySeconds = runCatching {
                    time - Instant.parse(planned).epochSecond
                }.getOrDefault(0).coerceAtLeast(0),
            )
        }
        return upcomingDepartures(departures, now)
    }

    // The published schema omits optional live-status fields. Filter explicit cancellation markers
    // conservatively without interpreting free-text service messages as structured status.
    private fun cancelled(row: JSONObject?): Boolean {
        if (row == null) return false
        if (row.optBoolean("isCancelled")) return true
        val status = row.optJSONArray("realtimeStatus") ?: return false
        return (0 until status.length()).any { status.optString(it) in setOf("CANCELLED", "DELETED") }
    }
}

/**
 * One GET with a time limit for the whole exchange. Cancelling closes the connection at once: the module's cleanup
 * waits for a running request, and the Bluetooth disconnect waits for the cleanup.
 */
internal suspend fun transitGet(url: String, maxBytes: Int = MAX_TRANSIT_BYTES): String {
    val call = transitHttp.newCall(Request.Builder().url(url).header("Accept", "application/json").build())
    return suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            // The supertype names this parameter with a single letter.
            @Suppress("PARAMETER_NAME_CHANGED_ON_OVERRIDE")
            override fun onFailure(call: Call, failure: IOException) {
                if (continuation.isActive) continuation.resumeWithException(failure)
            }

            override fun onResponse(call: Call, response: Response) {
                val text = runCatching { response.use { transitText(it, maxBytes) } }
                if (continuation.isActive) continuation.resumeWith(text)
            }
        })
    }
}

private fun transitText(response: Response, maxBytes: Int): String {
    check(response.code == 200) { "Transit service unavailable" }
    val bytes = response.body.byteStream().use { input ->
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (output.size() <= maxBytes) {
            val count = input.read(buffer, 0, minOf(buffer.size, maxBytes + 1 - output.size()))
            if (count < 0) break
            output.write(buffer, 0, count)
        }
        output.toByteArray()
    }
    require(bytes.size <= maxBytes) { "Transit response too large" }
    return bytes.toString(Charsets.UTF_8)
}

private const val MAX_TRANSIT_BYTES = 8 * 1024 * 1024

// Derived from the shared client; the first request builds it.
private val transitHttp: OkHttpClient by lazy {
    SharedHttp.client.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()
}
