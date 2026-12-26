package io.github.jonassjoh.kronaby.android.ui.settings

import android.app.DatePickerDialog
import android.content.DialogInterface
import android.widget.Toast
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jonassjoh.kronaby.android.R
import io.github.jonassjoh.kronaby.android.app.KronabyApplication
import io.github.jonassjoh.kronaby.android.app.LabState
import io.github.jonassjoh.kronaby.android.app.WatchRuntime
import io.github.jonassjoh.kronaby.android.persistence.SavedWatch
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionIcon
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionRow
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionSection
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionSymbol
import io.github.jonassjoh.kronaby.android.ui.designsystem.PageTitle
import io.github.jonassjoh.kronaby.android.ui.designsystem.copyOnLongPress
import io.github.jonassjoh.kronaby.android.ui.watch.connectionLabel
import io.github.jonassjoh.kronaby.android.ui.watch.dayAndTime
import io.github.jonassjoh.kronaby.android.ui.watch.mediumDate
import io.github.jonassjoh.kronaby.core.connection.SessionState
import io.github.jonassjoh.kronaby.core.protocol.BatteryLevel
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

@Composable
internal fun savedWatchName(watch: SavedWatch): String =
    watch.name.ifEmpty { stringResource(R.string.saved_watches_unnamed) }

/** Status line for a saved watch in lists: only the selected watch can be connected. */
@Composable
internal fun savedWatchStatus(watch: SavedWatch, state: LabState): String =
    if (state.selectedWatchAddress == watch.address) {
        connectionLabel(state.connection)
    } else {
        stringResource(R.string.state_disconnected)
    }

/** What confirming Forget does for a saved watch, given the link of its watch slot. */
internal enum class ForgetStep {
    /** Nothing holds the link. */
    NOW,

    /** The watch holds the link itself: it is disconnected, then forgotten. */
    AFTER_DISCONNECT,

    /** Another watch holds the link. That one is never disconnected for this; the user is asked to. */
    OTHER_WATCH_CONNECTED,

    /** The link is still being closed for another watch. */
    BUSY,
}

internal fun forgetStep(selected: Boolean, connection: SessionState, busy: Boolean): ForgetStep = when {
    connection == SessionState.DISCONNECTED && !busy -> ForgetStep.NOW
    selected -> ForgetStep.AFTER_DISCONNECT
    connection != SessionState.DISCONNECTED -> ForgetStep.OTHER_WATCH_CONNECTED
    else -> ForgetStep.BUSY
}

/** One saved watch: its connection, what it reports, and rename/forget. */
@Composable
internal fun WatchDetailScreen(
    model: WatchRuntime,
    state: LabState,
    address: String?,
    onReconnect: () -> Unit,
    onForgotten: () -> Unit,
) {
    val watch = state.savedWatches.firstOrNull { it.address == address } ?: return
    val selected = state.selectedWatchAddress == watch.address
    val connected = selected && state.connection == SessionState.READY
    val idle = state.connection == SessionState.DISCONNECTED && !state.busy
    val context = LocalContext.current
    var renaming by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    var forgetting by rememberSaveable { mutableStateOf(false) }
    var forgetPending by rememberSaveable { mutableStateOf(false) }
    val forgetStep = forgetStep(selected, state.connection, state.busy)
    val linkHolder = state.savedWatches.firstOrNull { it.address == state.selectedWatchAddress }
    val forgetRefusal = when (forgetStep) {
        ForgetStep.NOW, ForgetStep.AFTER_DISCONNECT -> null

        // A watch that connects for the first time is not saved yet and has no name to show.
        ForgetStep.OTHER_WATCH_CONNECTED -> linkHolder?.let {
            stringResource(R.string.saved_watches_forget_blocked, savedWatchName(it))
        } ?: stringResource(R.string.saved_watches_forget_failed)

        ForgetStep.BUSY -> stringResource(R.string.saved_watches_forget_failed)
    }

    PageTitle(savedWatchName(watch))
    Text(savedWatchStatus(watch, state), style = MaterialTheme.typography.titleMedium)

    if (connected) {
        CompanionSection(stringResource(R.string.section_watch)) {
            state.compatibility?.information?.let { information ->
                val unknown = stringResource(R.string.identity_unknown)
                CompanionRow(
                    stringResource(R.string.identity_model, information.model ?: unknown),
                    Modifier.copyOnLongPress(information.model),
                )
                CompanionRow(
                    stringResource(R.string.identity_firmware, information.firmware ?: unknown),
                    Modifier.copyOnLongPress(information.firmware),
                )
            }
            BatteryRow(state)
            CompanionRow(stringResource(R.string.disconnect), onClick = model::disconnect)
        }
    } else if (idle) {
        CompanionRow(
            stringResource(R.string.connect_watch),
            onClick = {
                if (selected || model.selectSavedWatch(watch.address)) onReconnect()
            },
        )
    } else if (selected) {
        CompanionRow(stringResource(R.string.cancel_connection), onClick = model::disconnect)
    }

    if (selected) BatterySection(model)

    CompanionSection(stringResource(R.string.saved_watches_manage)) {
        CompanionRow(stringResource(R.string.saved_watches_rename), enabled = !state.busy, onClick = {
            name = watch.name
            renaming = true
        }, trailing = { CompanionIcon(CompanionSymbol.CHEVRON_DOWN) })
        CompanionRow(stringResource(R.string.forget_watch), onClick = {
            if (forgetRefusal == null) {
                forgetting = true
            } else {
                Toast.makeText(context, forgetRefusal, Toast.LENGTH_LONG).show()
            }
        })
    }

    // Forgetting a connected watch disconnects first; the actual forget waits until the link is closed.
    LaunchedEffect(forgetPending, idle) {
        if (forgetPending && idle) {
            forgetPending = false
            if (model.forgetSavedWatch(watch.address)) {
                onForgotten()
                // A slot without saved watches is not listed any more; drop it so the list and slots stay in step.
                val app = context.applicationContext as KronabyApplication
                if (model.state.value.savedWatches.isEmpty() && app.removeSlot(model.slot)) {
                    (context as? android.app.Activity)?.recreate()
                }
            } else {
                Toast.makeText(context, R.string.saved_watches_forget_failed, Toast.LENGTH_LONG).show()
            }
        }
    }

    if (renaming) {
        AlertDialog(
            onDismissRequest = { renaming = false },
            title = { Text(stringResource(R.string.saved_watches_rename)) },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.saved_watches_name)) },
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    if (!SavedWatch.validName(name.trim())) {
                        Toast.makeText(context, R.string.saved_watches_invalid_name, Toast.LENGTH_SHORT).show()
                    } else if (model.renameSavedWatch(watch.address, name)) {
                        renaming = false
                    }
                }) { Text(stringResource(R.string.saved_watches_save)) }
            },
            dismissButton = {
                TextButton(onClick = { renaming = false }) { Text(stringResource(R.string.saved_watches_cancel)) }
            },
        )
    }
    if (forgetting) {
        AlertDialog(
            onDismissRequest = { forgetting = false },
            title = { Text(stringResource(R.string.forget_watch)) },
            text = { Text(stringResource(R.string.saved_watches_forget_body)) },
            confirmButton = {
                TextButton(onClick = {
                    forgetting = false
                    if (forgetRefusal != null) {
                        // The link was taken while the question was open.
                        Toast.makeText(context, forgetRefusal, Toast.LENGTH_LONG).show()
                    } else {
                        if (forgetStep == ForgetStep.AFTER_DISCONNECT) model.disconnect()
                        forgetPending = true
                    }
                }) { Text(stringResource(R.string.forget_watch)) }
            },
            dismissButton = {
                TextButton(onClick = { forgetting = false }) { Text(stringResource(R.string.saved_watches_cancel)) }
            },
        )
    }
}

/** When the battery was replaced (set by hand, or seen as normal again after a low level) and its readings. */
@Composable
private fun BatterySection(model: WatchRuntime) {
    val history by model.batteryHistory.collectAsStateWithLifecycle()
    val clearLabel = stringResource(R.string.battery_replaced_clear)
    val context = LocalContext.current
    val zone = ZoneId.systemDefault()
    CompanionSection(stringResource(R.string.battery_history_heading)) {
        val replaced = history.replacedAtMillis
        val days = history.daysSinceReplaced(System.currentTimeMillis(), zone)
        CompanionRow(
            stringResource(R.string.battery_replaced),
            subtitle = if (replaced == null) {
                stringResource(R.string.battery_replaced_unknown)
            } else {
                listOfNotNull(
                    mediumDate(context, replaced),
                    days?.let { pluralStringResource(R.plurals.battery_replaced_days, it.toInt(), it.toInt()) },
                ).joinToString(" · ")
            },
            onClick = {
                val shown = Instant.ofEpochMilli(replaced ?: System.currentTimeMillis()).atZone(zone).toLocalDate()
                DatePickerDialog(
                    context,
                    { _, year, month, day ->
                        val picked = LocalDate.of(year, month + 1, day).atTime(NOON, 0).atZone(zone).toInstant()
                        model.setBatteryReplaced(picked.toEpochMilli())
                    },
                    shown.year,
                    shown.monthValue - 1,
                    shown.dayOfMonth,
                ).apply {
                    datePicker.maxDate = System.currentTimeMillis()
                    setButton(DialogInterface.BUTTON_NEUTRAL, clearLabel) {
                            _,
                            _,
                        ->
                        model.setBatteryReplaced(null)
                    }
                }.show()
            },
            trailing = { CompanionIcon(CompanionSymbol.CHEVRON_DOWN) },
        )
        if (history.samples.isEmpty()) {
            CompanionRow(stringResource(R.string.battery_history_empty), muted = true)
        }
        history.samples.takeLast(SHOWN_SAMPLES).reversed().forEach { sample ->
            val level = sample.level?.let {
                stringResource(
                    when (it) {
                        BatteryLevel.NORMAL -> R.string.watch_battery_normal
                        BatteryLevel.LOW -> R.string.battery_level_low
                        BatteryLevel.CRITICAL -> R.string.battery_level_critical
                    },
                )
            }
            CompanionRow(
                listOfNotNull(sample.percent?.let { stringResource(R.string.watch_battery_percent, it) }, level)
                    .joinToString(" · "),
                subtitle = dayAndTime(context, sample.atMillis),
            )
        }
    }
}

private const val SHOWN_SAMPLES = 10
private const val NOON = 12

@Composable
private fun BatteryRow(state: LabState) {
    val battery = state.battery
    val level = battery.level?.let {
        stringResource(
            when (it) {
                BatteryLevel.NORMAL -> R.string.watch_battery_normal
                BatteryLevel.LOW -> R.string.watch_battery_low
                BatteryLevel.CRITICAL -> R.string.watch_battery_critical
            },
        )
    }
    val value = listOfNotNull(
        battery.percent?.let { stringResource(R.string.watch_battery_percent, it) },
        level,
        stringResource(R.string.watch_battery_charging).takeIf { battery.charging == true },
    ).joinToString(" · ").ifEmpty { stringResource(R.string.watch_battery_unknown) }
    CompanionRow(stringResource(R.string.watch_battery_title), subtitle = value)
}
