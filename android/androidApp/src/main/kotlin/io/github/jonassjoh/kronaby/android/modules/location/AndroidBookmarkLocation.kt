package io.github.jonassjoh.kronaby.android.modules.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import io.github.jonassjoh.kronaby.core.actions.SavedPlace
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal class AndroidBookmarkLocation(private val context: Context) {
    fun permitted(): Boolean = granted(Manifest.permission.ACCESS_COARSE_LOCATION) ||
        granted(Manifest.permission.ACCESS_FINE_LOCATION)

    /** Last known position without waiting for a fix (profile switching by place). */
    fun lastKnown(): Pair<Double, Double>? = newestCached()?.let { it.latitude to it.longitude }

    /** The newest cached fix, of any age: a caller that sends it on has to say how old it is. */
    @SuppressLint("MissingPermission") // Checked first.
    fun newestCached(): Location? {
        if (!permitted()) return null
        val manager = context.getSystemService(LocationManager::class.java) ?: return null
        return manager.getProviders(true).mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull { it.time }
    }

    /** "Allow all the time": lets the lost-watch capture run while the app is closed. */
    fun backgroundPermitted(): Boolean = permitted() && granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION)

    private fun granted(permission: String) = ContextCompat.checkSelfPermission(context, permission) ==
        PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission") // Both permission levels are checked immediately before requesting a fix.
    suspend fun fetch(): SavedPlace {
        check(permitted())
        val manager = context.getSystemService(LocationManager::class.java)
        val provider = when {
            manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER

            granted(
                Manifest.permission.ACCESS_FINE_LOCATION,
            ) && manager.isProviderEnabled(LocationManager.GPS_PROVIDER) ->
                LocationManager.GPS_PROVIDER

            else -> error("Location unavailable")
        }
        return withTimeoutOrNull(REQUEST_TIMEOUT_MILLIS) {
            suspendCancellableCoroutine<SavedPlace> { continuation ->
                val cancellation = CancellationSignal()
                continuation.invokeOnCancellation { cancellation.cancel() }
                LocationManagerCompat.getCurrentLocation(
                    manager,
                    provider,
                    cancellation,
                    ContextCompat.getMainExecutor(context),
                ) { location ->
                    if (!continuation.isActive) return@getCurrentLocation
                    val value = runCatching {
                        checkNotNull(location)
                        val ageNanos = SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos
                        check(ageNanos >= 0 && SavedPlace.recent(ageNanos / 1_000_000) && location.hasAccuracy())
                        SavedPlace(location.latitude, location.longitude, location.accuracy.toDouble(), location.time)
                    }
                    value.fold({ continuation.resume(it) }, { continuation.resumeWithException(it) })
                }
            }
        } ?: error("Location request timed out")
    }

    private companion object {
        const val REQUEST_TIMEOUT_MILLIS = 15_000L
    }
}
