package io.github.jonassjoh.kronaby.android.ui.settings

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jonassjoh.kronaby.android.R
import io.github.jonassjoh.kronaby.android.location.LostWatchController
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionIcon
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionRow
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionSwitchRow
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionSymbol
import io.github.jonassjoh.kronaby.android.ui.designsystem.PageTitle
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
internal fun LostWatchScreen(controller: LostWatchController, backgroundPermitted: () -> Boolean = { false }) {
    val state by controller.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // Counted up when a permission dialog closes or the app comes back from Android's settings (where "Allow all the
    // time" is given), so the permission is read again; nothing else redraws the page then.
    var checked by remember { mutableIntStateOf(0) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) checked++ }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val backgroundAllowed = remember(checked) { backgroundPermitted() }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        checked++
    }
    PageTitle(stringResource(R.string.lost_watch_title))
    Text(stringResource(R.string.lost_watch_explanation))
    CompanionRow(stringResource(R.string.bookmark_allow), onClick = {
        permission.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
    })
    val background = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { checked++ }
    if (Build.VERSION.SDK_INT >= 29 && !backgroundAllowed) {
        CompanionRow(
            stringResource(R.string.lost_watch_background),
            subtitle = stringResource(R.string.lost_watch_background_description),
            onClick = { background.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION) },
        )
    }
    CompanionSwitchRow(
        stringResource(R.string.lost_watch_enable),
        stringResource(if (backgroundAllowed) R.string.lost_watch_always else R.string.lost_watch_foreground),
        checked = state.enabled,
        enabled = state.selected,
        onChange = { controller.setEnabled(it) },
    )
    if (state.busy) Text(stringResource(R.string.lost_watch_waiting))
    state.place?.let { place ->
        Text(stringResource(R.string.bookmark_coordinates, place.latitude, place.longitude))
        Text(stringResource(R.string.bookmark_accuracy, place.accuracyMeters))
        Text(
            DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM)
                .format(Instant.ofEpochMilli(place.capturedAt).atZone(ZoneId.systemDefault())),
        )
        CompanionRow(stringResource(R.string.bookmark_open), onClick = {
            val point = "${place.latitude},${place.longitude}"
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:$point?q=$point")))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(context, R.string.bookmark_open_failed, Toast.LENGTH_SHORT).show()
            }
        }, trailing = { CompanionIcon(CompanionSymbol.CHEVRON) })
        CompanionRow(stringResource(R.string.bookmark_clear), onClick = { controller.clear() })
    } ?: Text(stringResource(R.string.lost_watch_none))
    state.message?.let { Text(stringResource(it)) }
}
