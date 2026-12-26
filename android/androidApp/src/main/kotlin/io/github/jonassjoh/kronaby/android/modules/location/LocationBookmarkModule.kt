package io.github.jonassjoh.kronaby.android.modules.location

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.core.app.ActivityCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jonassjoh.kronaby.android.R
import io.github.jonassjoh.kronaby.android.modules.ModuleEditor
import io.github.jonassjoh.kronaby.android.modules.ModuleEnvironment
import io.github.jonassjoh.kronaby.android.modules.WatchModule
import io.github.jonassjoh.kronaby.android.persistence.WatchActionStore
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionIcon
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionRow
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionSymbol
import io.github.jonassjoh.kronaby.core.actions.ActionAssignment
import io.github.jonassjoh.kronaby.core.actions.PhoneActionFeature
import io.github.jonassjoh.kronaby.core.actions.WatchAction
import io.github.jonassjoh.kronaby.core.actions.WatchFeature
import io.github.jonassjoh.kronaby.core.connection.SessionState
import io.github.jonassjoh.kronaby.core.connection.WatchSession
import io.github.jonassjoh.kronaby.core.protocol.WatchButtonEvent
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

class LocationBookmarkModule(
    private val context: Context,
    private val environment: ModuleEnvironment,
    override val action: WatchAction = WatchAction.LOCATION_BOOKMARK,
) : WatchModule {
    override val title = R.string.bookmark_title
    override val description = R.string.bookmark_description
    private var trigger: PhoneActionFeature? = null
    override val feature: WatchFeature? get() = trigger
    private val location = AndroidBookmarkLocation(context)

    // With location allowed "all the time" a press can save the place while the app is closed, like lost-watch.
    private val canCapture = { environment.foreground() || location.backgroundPermitted() }
    private val capture = BookmarkCapture(
        environment.scope,
        canCapture,
        location::fetch,
        { environment.report(context.getString(R.string.bookmark_failed)) },
    )
    override val working get() = capture.working
    override fun load(store: WatchActionStore?) = capture.load(store)
    override fun bind(session: WatchSession) {
        deactivate()
        trigger = PhoneActionFeature(session, action)
    }
    override fun deactivate() = capture.cancel()
    override fun onDisconnected() = deactivate()

    override fun onEvent(event: WatchButtonEvent, assignment: ActionAssignment?) {
        if (trigger?.requested(event, assignment) == true) request()
    }

    private fun request() {
        // Not through environment.busy or execute: the place is found and kept on the phone, so a watch busy with a
        // notification must not cost the press. A ready watch and an enabled action are still needed.
        val host = environment.state.value
        if (host.connection != SessionState.READY || !host.moduleEnablement.isEnabled(action)) return
        if (environment.disconnecting() || working) return
        if (!canCapture() || !location.permitted()) {
            environment.report(context.getString(R.string.bookmark_access))
            return
        }
        capture.capture()
    }

    private fun open(intent: Intent) {
        try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (
            _: ActivityNotFoundException,
        ) {
            environment.report(context.getString(R.string.bookmark_open_failed))
        }
    }

    @Composable
    override fun rememberEditor(): ModuleEditor {
        val activity = LocalActivity.current
        var granted by remember { mutableStateOf(location.permitted()) }
        var background by remember { mutableStateOf(location.backgroundPermitted()) }
        val backgroundPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            background = location.backgroundPermitted()
        }
        var blocked by rememberSaveable { mutableStateOf(false) }
        val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            granted = location.permitted()
            // Without a rationale after a refusal, Android no longer shows its dialog: offer app settings instead.
            blocked = !granted && activity != null &&
                LOCATION_PERMISSIONS.none { ActivityCompat.shouldShowRequestPermissionRationale(activity, it) }
        }
        LifecycleResumeEffect(Unit) {
            granted = location.permitted()
            background = location.backgroundPermitted()
            onPauseOrDispose { }
        }
        return object : ModuleEditor {
            @Composable
            override fun Guide() {
                val place by capture.place.collectAsStateWithLifecycle()
                val busy by capture.busy.collectAsStateWithLifecycle()
                if (!granted && !blocked) {
                    CompanionRow(stringResource(R.string.bookmark_allow), onClick = {
                        permission.launch(LOCATION_PERMISSIONS)
                    })
                } else if (!granted) {
                    CompanionRow(stringResource(R.string.bookmark_app_settings), onClick = {
                        open(
                            Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:${context.packageName}"),
                            ),
                        )
                    }, trailing = { CompanionIcon(CompanionSymbol.CHEVRON) })
                }
                if (granted && background) {
                    Text(stringResource(R.string.bookmark_background_on))
                } else if (granted && Build.VERSION.SDK_INT >= 29) {
                    CompanionRow(
                        stringResource(R.string.bookmark_background),
                        subtitle = stringResource(R.string.lost_watch_background_description),
                        onClick = { backgroundPermission.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION) },
                    )
                }
                CompanionRow(stringResource(R.string.bookmark_capture), enabled = !busy, onClick = ::request)
                place?.let { saved ->
                    Text(stringResource(R.string.bookmark_coordinates, saved.latitude, saved.longitude))
                    Text(stringResource(R.string.bookmark_accuracy, saved.accuracyMeters))
                    Text(
                        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM)
                            .format(Instant.ofEpochMilli(saved.capturedAt).atZone(ZoneId.systemDefault())),
                    )
                    CompanionRow(stringResource(R.string.bookmark_open), onClick = {
                        val point = "${saved.latitude},${saved.longitude}"
                        open(Intent(Intent.ACTION_VIEW, Uri.parse("geo:$point?q=$point")))
                    }, trailing = { CompanionIcon(CompanionSymbol.CHEVRON) })
                    CompanionRow(stringResource(R.string.bookmark_clear), onClick = { capture.clear() })
                } ?: Text(stringResource(R.string.bookmark_none))
            }
        }
    }
}

private val LOCATION_PERMISSIONS =
    arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
