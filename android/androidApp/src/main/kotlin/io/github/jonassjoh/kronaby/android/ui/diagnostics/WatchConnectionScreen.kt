package io.github.jonassjoh.kronaby.android.ui.diagnostics

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jonassjoh.kronaby.android.R
import io.github.jonassjoh.kronaby.android.app.LabState
import io.github.jonassjoh.kronaby.android.app.WatchRuntime
import io.github.jonassjoh.kronaby.android.bluetooth.DeviceListing
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionIcon
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionRow
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionSection
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionSymbol
import io.github.jonassjoh.kronaby.android.ui.designsystem.PageTitle
import io.github.jonassjoh.kronaby.android.ui.designsystem.copyOnLongPress
import io.github.jonassjoh.kronaby.core.connection.SessionState

/** Connect a watch. Technical details live on the Diagnostics page under Settings → Tools. */
@Composable
internal fun WatchConnectionScreen(
    model: WatchRuntime,
    state: LabState,
    onScan: () -> Unit,
    onKnownDevices: () -> Unit,
) {
    PageTitle(stringResource(R.string.diagnostics))
    ConnectionStatus(state)

    when {
        state.connection == SessionState.READY -> ConnectedWatch(state, model)

        state.connection != SessionState.DISCONNECTED || state.busy -> {
            CompanionRow(stringResource(R.string.cancel_connection), onClick = model::disconnect)
        }

        else -> WatchList(state, model, onScan, onKnownDevices)
    }
}

@Composable
private fun ConnectionStatus(state: LabState) {
    Column {
        val status = when (state.connection) {
            SessionState.DISCONNECTED -> R.string.state_disconnected
            SessionState.CONNECTING -> R.string.state_connecting
            SessionState.DISCOVERING_COMMANDS -> R.string.state_discovering
            SessionState.READING_IDENTIFICATION -> R.string.state_identifying
            SessionState.READY -> R.string.state_ready
        }
        Text(stringResource(status), style = MaterialTheme.typography.titleMedium)
        if (state.connection == SessionState.DISCOVERING_COMMANDS) {
            Text(
                stringResource(R.string.first_connection_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ConnectedWatch(state: LabState, model: WatchRuntime) {
    val information = state.compatibility?.information
    CompanionSection(stringResource(R.string.section_watch)) {
        CompanionRow(
            information?.model ?: stringResource(R.string.watch_generic),
            Modifier.copyOnLongPress(listOfNotNull(information?.model, information?.firmware).joinToString(" ")),
            subtitle = information?.firmware?.let { stringResource(R.string.identity_firmware, it) },
        )
        CompanionRow(
            stringResource(R.string.vibrate),
            onClick = model::vibrate,
            enabled = state.canVibrate && !state.busy,
        )
        val finding by model.findingWatch.collectAsStateWithLifecycle()
        CompanionRow(
            stringResource(if (finding) R.string.find_watch_stop else R.string.find_watch),
            subtitle = stringResource(R.string.find_watch_description),
            onClick = { if (finding) model.stopFindWatch() else model.findWatch() },
            enabled = state.canVibrate,
        )
        val appContext = androidx.compose.ui.platform.LocalContext.current.applicationContext
        var fast by rememberSaveable {
            mutableStateOf(io.github.jonassjoh.kronaby.android.bluetooth.AndroidWatchTransport.fastResponse(appContext))
        }
        io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionSwitchRow(
            stringResource(R.string.fast_response),
            stringResource(R.string.fast_response_description),
            fast,
        ) {
            fast = it
            io.github.jonassjoh.kronaby.android.bluetooth.AndroidWatchTransport.setFastResponse(appContext, it)
        }
        CompanionRow(
            stringResource(R.string.sync_time),
            onClick = model::syncTime,
            enabled = !state.busy,
        )
        CompanionRow(
            stringResource(R.string.finish_setup),
            subtitle = stringResource(R.string.finish_setup_description),
            onClick = model::finishSetup,
            enabled = !state.busy,
        )
        CompanionRow(stringResource(R.string.disconnect), onClick = model::disconnect)
    }
}

@Composable
private fun WatchList(state: LabState, model: WatchRuntime, onScan: () -> Unit, onKnownDevices: () -> Unit) {
    val (watches, otherDevices) = state.devices.partition { it.watchCandidate }
    var showOtherDevices by rememberSaveable { mutableStateOf(false) }

    CompanionSection(stringResource(R.string.watches_heading)) {
        if (watches.isEmpty()) {
            Text(
                stringResource(R.string.no_watch_found),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        watches.forEach { DeviceRow(it, showAddress = false) { model.connect(it.id) } }
        if (state.scanning) {
            CompanionRow(
                stringResource(R.string.scanning),
                subtitle = stringResource(R.string.stop_scan),
                onClick = model::stopScan,
            )
        } else {
            CompanionRow(stringResource(R.string.scan), onClick = onScan)
        }
        CompanionRow(stringResource(R.string.known_devices), onClick = onKnownDevices, enabled = !state.scanning)
        if (otherDevices.isNotEmpty()) {
            CompanionRow(
                stringResource(R.string.other_devices, otherDevices.size),
                onClick = { showOtherDevices = true },
                muted = true,
                trailing = { CompanionIcon(CompanionSymbol.CHEVRON_DOWN) },
            )
        }
    }

    if (showOtherDevices) {
        AlertDialog(
            onDismissRequest = { showOtherDevices = false },
            title = { Text(stringResource(R.string.other_devices_title)) },
            text = {
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(otherDevices, key = { it.id }) { device ->
                        DeviceRow(device, showAddress = true) {
                            showOtherDevices = false
                            model.connect(device.id)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showOtherDevices = false }) { Text(stringResource(R.string.dial_close)) }
            },
        )
    }
}

@Composable
private fun DeviceRow(device: DeviceListing, showAddress: Boolean, onClick: () -> Unit) {
    val details = buildList {
        if (showAddress) add(device.id)
        if (device.paired) add(stringResource(R.string.device_paired))
        if (device.connectedToPhone) add(stringResource(R.string.device_phone_connected))
        device.signal?.let { add(stringResource(R.string.device_signal, it)) }
    }
    CompanionRow(
        device.name ?: stringResource(R.string.unnamed_device),
        subtitle = details.joinToString(" · ").ifEmpty { null },
        onClick = onClick,
        trailing = { CompanionIcon(CompanionSymbol.CHEVRON) },
    )
}
