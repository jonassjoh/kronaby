package io.github.jonassjoh.kronaby.android.ui.settings

import android.Manifest
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jonassjoh.kronaby.android.R
import io.github.jonassjoh.kronaby.android.app.WatchRuntime
import io.github.jonassjoh.kronaby.android.persistence.ProfileCodec
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionRow
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionSection
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionSwitchRow
import io.github.jonassjoh.kronaby.android.ui.designsystem.NumberStepper
import io.github.jonassjoh.kronaby.android.ui.designsystem.PageTitle
import io.github.jonassjoh.kronaby.android.ui.designsystem.TimeSetting
import io.github.jonassjoh.kronaby.android.ui.designsystem.WeekdaySetting
import io.github.jonassjoh.kronaby.android.ui.diagnostics.buttonLabel
import io.github.jonassjoh.kronaby.android.ui.dial.DialChoice
import io.github.jonassjoh.kronaby.android.ui.shell.LocalUndo
import io.github.jonassjoh.kronaby.core.profiles.ProfileNotifications
import io.github.jonassjoh.kronaby.core.profiles.ProfilePart
import io.github.jonassjoh.kronaby.core.profiles.ProfilePlace
import io.github.jonassjoh.kronaby.core.protocol.WatchButton

/** Watch profiles: pusher profiles per pusher, the notification limit, and switching by time and place. */
@Composable
internal fun WatchProfilesScreen(model: WatchRuntime) {
    val profiles by model.watchProfiles.collectAsStateWithLifecycle()
    val active by model.activeWatchProfile.collectAsStateWithLifecycle()
    val pusherProfiles by model.profiles.collectAsStateWithLifecycle()
    val state by model.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val undo = LocalUndo.current
    val resources = LocalResources.current
    var name by rememberSaveable { mutableStateOf("") }
    // The watch profile whose "by place" switch asked for the location permission.
    var placeRequestedFor by rememberSaveable { mutableStateOf<String?>(null) }
    val location = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        // The dialog is closed: with the permission the position may be readable now.
        val profile = model.watchProfiles.value.firstOrNull { it.name == placeRequestedFor }
        placeRequestedFor = null
        val here = model.currentPlace()
        if (profile != null && here != null) {
            model.updateWatchProfile(profile.copy(place = ProfilePlace(here.first, here.second)))
        } else if (profile != null) {
            Toast.makeText(context, R.string.profiles_no_place, Toast.LENGTH_LONG).show()
        }
    }
    PageTitle(stringResource(R.string.watch_profiles_title))
    Text(stringResource(R.string.watch_profiles_description), style = MaterialTheme.typography.bodySmall)
    if (!state.hasSelectedWatch) {
        // Profiles are stored with a watch: without one, whatever is made here would be gone again.
        Text(stringResource(R.string.save_blocked_no_watch))
        return
    }
    CompanionSection(stringResource(R.string.watch_profiles_new)) {
        OutlinedTextField(
            value = name,
            onValueChange = { name = it.take(40) },
            label = { Text(stringResource(R.string.profiles_name)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        CompanionRow(stringResource(R.string.watch_profiles_create), enabled = name.isNotBlank(), onClick = {
            if (!ProfileCodec.validName(name.trim())) {
                Toast.makeText(context, R.string.profiles_name_invalid, Toast.LENGTH_SHORT).show()
            } else if (model.createWatchProfile(name)) {
                name = ""
            } else {
                Toast.makeText(context, R.string.profiles_name_taken, Toast.LENGTH_SHORT).show()
            }
        })
    }
    val shared by model.sharedParts.collectAsStateWithLifecycle()
    CompanionSection(stringResource(R.string.profiles_shared_heading)) {
        ProfilePart.entries.forEach { part ->
            CompanionSwitchRow(
                stringResource(
                    when (part) {
                        ProfilePart.WATCH_FACE -> R.string.menu_watch_face
                        ProfilePart.ALARMS -> R.string.menu_alarms
                    },
                ),
                "",
                part in shared,
            ) { model.setPartShared(part, it) }
        }
        Text(stringResource(R.string.profiles_shared_guide), style = MaterialTheme.typography.bodySmall)
    }
    profiles.forEach { profile ->
        ProfileCard {
            ProfileName(profile.name, profile.name == active)
            Text(stringResource(R.string.watch_profiles_pushers), style = MaterialTheme.typography.bodySmall)
            WatchButton.entries.forEach { button ->
                DialChoice(
                    stringResource(R.string.pusher_name, buttonLabel(button)),
                    profile.pushers[button],
                    listOf<String?>(null) + pusherProfiles.map { it.name },
                    { it ?: stringResource(R.string.watch_profiles_keep) },
                    true,
                    { choice ->
                        val pushers = if (choice ==
                            null
                        ) {
                            profile.pushers - button
                        } else {
                            profile.pushers + (button to choice)
                        }
                        model.updateWatchProfile(profile.copy(pushers = pushers))
                    },
                )
            }
            DialChoice(
                stringResource(R.string.profiles_notifications),
                profile.notifications,
                ProfileNotifications.entries,
                {
                    stringResource(
                        when (it) {
                            ProfileNotifications.ALL -> R.string.profiles_notifications_all
                            ProfileNotifications.CALLS_ONLY -> R.string.profiles_notifications_calls
                            ProfileNotifications.NONE -> R.string.profiles_notifications_none
                        },
                    )
                },
                true,
                { model.updateWatchProfile(profile.copy(notifications = it)) },
            )
            CompanionSwitchRow(
                stringResource(R.string.profiles_by_time),
                "",
                profile.days != 0,
            ) { model.updateWatchProfile(profile.copy(days = if (it) 0b0111110 else 0)) }
            if (profile.days != 0) {
                WeekdaySetting(profile.days) { model.updateWatchProfile(profile.copy(days = it)) }
                TimeSetting(stringResource(R.string.notification_quiet_start), profile.startMinute) {
                    model.updateWatchProfile(profile.copy(startMinute = it))
                }
                TimeSetting(stringResource(R.string.notification_quiet_end), profile.endMinute) {
                    model.updateWatchProfile(profile.copy(endMinute = it))
                }
            }
            CompanionSwitchRow(
                stringResource(R.string.profiles_by_place),
                profile.place?.let { stringResource(R.string.bookmark_coordinates, it.latitude, it.longitude) }
                    ?: "",
                profile.place != null,
            ) { on ->
                if (!on) {
                    model.updateWatchProfile(profile.copy(place = null))
                } else {
                    val here = model.currentPlace()
                    if (here == null) {
                        // The launcher's answer stores the place, or says that there is none.
                        placeRequestedFor = profile.name
                        location.launch(
                            arrayOf(
                                Manifest.permission.ACCESS_COARSE_LOCATION,
                                Manifest.permission.ACCESS_FINE_LOCATION,
                            ),
                        )
                    } else {
                        model.updateWatchProfile(profile.copy(place = ProfilePlace(here.first, here.second)))
                    }
                }
            }
            profile.place?.let { place ->
                NumberStepper(stringResource(R.string.profiles_radius), place.radiusMeters, 50..5000, step = 50) {
                    model.updateWatchProfile(profile.copy(place = place.copy(radiusMeters = it)))
                }
                CompanionRow(stringResource(R.string.profiles_use_here), onClick = {
                    model.currentPlace()?.let { here ->
                        model.updateWatchProfile(
                            profile.copy(place = place.copy(latitude = here.first, longitude = here.second)),
                        )
                    }
                })
            }
            // Also for the one in use: puts its pushers in place again after they were changed.
            CompanionRow(stringResource(R.string.watch_profiles_use), onClick = {
                if (!model.applyWatchProfile(profile.name)) {
                    Toast.makeText(context, R.string.profiles_apply_failed, Toast.LENGTH_SHORT).show()
                }
            })
            if (profile.name == active) {
                CompanionRow(stringResource(R.string.watch_profiles_stop), onClick = { model.stopWatchProfile() })
            }
            CompanionRow(
                stringResource(R.string.profiles_delete),
                onClick = {
                    undo.offer(
                        resources.getString(R.string.undo_removed, profile.name),
                        model.deleteWatchProfileWithUndo(profile.name),
                    )
                },
                divider = false,
            )
        }
    }
    Text(stringResource(R.string.watch_profiles_guide), style = MaterialTheme.typography.bodySmall)
}
