package io.github.jonassjoh.kronaby.android.ui.dial

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import io.github.jonassjoh.kronaby.android.R
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionIcon
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionRow
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionSwitchRow
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionSymbol
import io.github.jonassjoh.kronaby.core.dial.DialContent
import io.github.jonassjoh.kronaby.core.dial.DialSettings
import io.github.jonassjoh.kronaby.core.dial.RainPeriod
import io.github.jonassjoh.kronaby.core.dial.TemperatureScale
import io.github.jonassjoh.kronaby.core.dial.TemperatureUnit
import io.github.jonassjoh.kronaby.core.dial.UvPeriod
import java.time.ZoneId

@Composable
internal fun <T> DialChoice(
    title: String,
    selected: T,
    options: List<T>,
    label: @Composable (T) -> String,
    enabled: Boolean,
    onSelect: (T) -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Box {
        CompanionRow(title, subtitle = label(selected), enabled = enabled, onClick = {
            expanded = true
        }, trailing = { CompanionIcon(CompanionSymbol.CHEVRON_DOWN) })
        DropdownMenu(expanded && enabled, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(text = { Text(label(option)) }, onClick = {
                    onSelect(option)
                    expanded = false
                })
            }
        }
    }
}

@Composable
internal fun contentLabel(content: DialContent): String = stringResource(
    when (content) {
        DialContent.TIME -> R.string.dial_time
        DialContent.WORLD_TIME -> R.string.dial_world_time
        DialContent.TEMPERATURE -> R.string.dial_temperature
        DialContent.SUN -> R.string.dial_sun
        DialContent.RAIN -> R.string.dial_rain
        DialContent.DAY_OF_WEEK -> R.string.dial_day_of_week
        DialContent.UV_INDEX -> R.string.dial_uv
        DialContent.DATE -> R.string.dial_date
        DialContent.STEPS -> R.string.dial_steps
        DialContent.PHONE_BATTERY -> R.string.dial_phone_battery
        DialContent.HOME_ASSISTANT -> R.string.dial_home_assistant
        DialContent.DAY_PROGRESS -> R.string.dial_day_progress
        DialContent.YEAR_PROGRESS -> R.string.dial_year_progress
        DialContent.MOON_PHASE -> R.string.dial_moon
        DialContent.HUMIDITY -> R.string.dial_humidity
        DialContent.WIND -> R.string.dial_wind
        DialContent.AIR_QUALITY -> R.string.dial_air_quality
        DialContent.NEXT_ALARM -> R.string.dial_next_alarm
        DialContent.NEXT_EVENT -> R.string.dial_next_event
    },
)

@Composable
internal fun ZoneSetting(title: String, zone: String, enabled: Boolean, onSelect: (String) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val zones = remember { ZoneId.getAvailableZoneIds().sorted() }
    CompanionRow(title, subtitle = zone.replace('_', ' '), enabled = enabled, onClick = {
        query = ""
        open = true
    }, trailing = { CompanionIcon(CompanionSymbol.CHEVRON_DOWN) })
    if (open && enabled) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(title) },
            text = {
                Column {
                    OutlinedTextField(
                        query,
                        { query = it },
                        singleLine = true,
                        label = {
                            Text(stringResource(R.string.dial_search_zones))
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    LazyColumn(Modifier.heightIn(max = 360.dp)) {
                        items(
                            zones.filter {
                                it.replace('_', ' ').contains(query, ignoreCase = true)
                            },
                            key = { it },
                        ) { id ->
                            TextButton(onClick = {
                                onSelect(id)
                                open = false
                            }) { Text(id.replace('_', ' ')) }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.dial_close)) } },
        )
    }
}

@Composable
internal fun DialSettingsEditor(
    settings: DialSettings,
    editable: Boolean,
    supports: (DialContent) -> Boolean,
    title: String = stringResource(R.string.dial_content),
    onChange: (DialSettings) -> Unit,
) {
    DialChoice(
        title,
        settings.content,
        DialContent.entries.filter(supports),
        { contentLabel(it) },
        editable,
        { onChange(settings.copy(content = it)) },
    )
    when (settings.content) {
        DialContent.WORLD_TIME -> {
            ZoneSetting(stringResource(R.string.dial_zone), settings.zone, editable) {
                onChange(settings.copy(zone = it))
            }
            CompanionSwitchRow(
                stringResource(R.string.dial_home_time),
                stringResource(R.string.dial_home_description),
                checked = settings.homeTime,
                enabled = editable,
                onChange = { onChange(settings.copy(homeTime = it, homeZone = ZoneId.systemDefault().id)) },
            )
            if (settings.homeTime) {
                ZoneSetting(stringResource(R.string.dial_home_zone), settings.homeZone, editable) {
                    onChange(settings.copy(homeZone = it))
                }
            }
            TwentyFourHourSwitch(settings, editable, onChange)
        }

        DialContent.TEMPERATURE -> {
            CompanionSwitchRow(
                stringResource(R.string.dial_feels_like),
                "",
                checked = settings.feelsLike,
                enabled = editable,
                onChange = {
                    onChange(settings.copy(feelsLike = it))
                },
            )
            DialChoice(
                stringResource(R.string.dial_unit),
                settings.unit,
                TemperatureUnit.entries,
                {
                    stringResource(
                        if (it ==
                            TemperatureUnit.CELSIUS
                        ) {
                            R.string.dial_celsius
                        } else {
                            R.string.dial_fahrenheit
                        },
                    )
                },
                editable,
                { onChange(settings.copy(unit = it)) },
            )
            DialChoice(
                stringResource(R.string.dial_scale),
                settings.scale,
                TemperatureScale.entries,
                {
                    stringResource(
                        when (it) {
                            TemperatureScale.MINUTES -> R.string.dial_minutes
                            TemperatureScale.HUNDRED -> R.string.dial_hundred
                            TemperatureScale.THIRTY -> R.string.dial_thirty
                        },
                    )
                },
                editable,
                { onChange(settings.copy(scale = it)) },
            )
            Text(
                stringResource(R.string.dial_temperature_scale_description),
                style = MaterialTheme.typography.bodySmall,
            )
        }

        DialContent.RAIN -> {
            DialChoice(
                stringResource(R.string.dial_rain_period),
                settings.rainPeriod,
                RainPeriod.entries,
                {
                    stringResource(
                        if (it ==
                            RainPeriod.NEXT_HOUR
                        ) {
                            R.string.dial_next_hour
                        } else {
                            R.string.dial_rest_of_day
                        },
                    )
                },
                editable,
                { onChange(settings.copy(rainPeriod = it)) },
            )
            Text(stringResource(R.string.dial_rain_scale_description), style = MaterialTheme.typography.bodySmall)
        }

        DialContent.UV_INDEX -> {
            DialChoice(
                stringResource(R.string.dial_rain_period),
                settings.uvPeriod,
                UvPeriod.entries,
                {
                    stringResource(
                        if (it == UvPeriod.CURRENT_HOUR) R.string.dial_uv_hourly else R.string.dial_uv_daily_maximum,
                    )
                },
                editable,
                { onChange(settings.copy(uvPeriod = it)) },
            )
            Text(stringResource(R.string.dial_uv_description), style = MaterialTheme.typography.bodySmall)
        }

        DialContent.SUN -> Text(
            stringResource(R.string.dial_sun_description),
            style = MaterialTheme.typography.bodySmall,
        )

        DialContent.DATE -> Text(
            stringResource(R.string.dial_date_description),
            style = MaterialTheme.typography.bodySmall,
        )

        DialContent.STEPS -> Text(
            stringResource(R.string.dial_steps_description),
            style = MaterialTheme.typography.bodySmall,
        )

        DialContent.HOME_ASSISTANT -> {
            androidx.compose.material3.OutlinedTextField(
                value = settings.haEntity,
                onValueChange = { onChange(settings.copy(haEntity = it.take(120).trim())) },
                label = { Text(stringResource(R.string.ha_entity)) },
                singleLine = true,
                enabled = editable,
            )
            io.github.jonassjoh.kronaby.android.ui.designsystem.NumberStepper(
                stringResource(R.string.dial_ha_min),
                settings.haMin,
                -1000..100000,
                editable,
                step = 5,
            ) { onChange(settings.copy(haMin = it)) }
            io.github.jonassjoh.kronaby.android.ui.designsystem.NumberStepper(
                stringResource(R.string.dial_ha_max),
                settings.haMax,
                -1000..100000,
                editable,
                step = 5,
            ) { onChange(settings.copy(haMax = it)) }
            Text(stringResource(R.string.dial_ha_description), style = MaterialTheme.typography.bodySmall)
        }

        DialContent.PHONE_BATTERY -> Text(
            stringResource(R.string.dial_phone_battery_description),
            style = MaterialTheme.typography.bodySmall,
        )

        DialContent.DAY_PROGRESS, DialContent.YEAR_PROGRESS -> Text(
            stringResource(R.string.dial_progress_description),
            style = MaterialTheme.typography.bodySmall,
        )

        DialContent.MOON_PHASE -> Text(
            stringResource(R.string.dial_moon_description),
            style = MaterialTheme.typography.bodySmall,
        )

        DialContent.HUMIDITY, DialContent.WIND, DialContent.AIR_QUALITY -> Text(
            stringResource(
                when (settings.content) {
                    DialContent.HUMIDITY -> R.string.dial_humidity_description
                    DialContent.WIND -> R.string.dial_wind_description
                    else -> R.string.dial_air_quality_description
                },
            ),
            style = MaterialTheme.typography.bodySmall,
        )

        DialContent.NEXT_ALARM -> {
            Text(stringResource(R.string.dial_next_alarm_description), style = MaterialTheme.typography.bodySmall)
            TwentyFourHourSwitch(settings, editable, onChange)
        }

        DialContent.NEXT_EVENT -> {
            CalendarPermissionRow()
            Text(stringResource(R.string.dial_next_event_description), style = MaterialTheme.typography.bodySmall)
            TwentyFourHourSwitch(settings, editable, onChange)
        }

        DialContent.DAY_OF_WEEK, DialContent.TIME -> Unit
    }
}

@Composable
private fun TwentyFourHourSwitch(settings: DialSettings, editable: Boolean, onChange: (DialSettings) -> Unit) {
    CompanionSwitchRow(
        stringResource(R.string.dial_twenty_four),
        stringResource(R.string.dial_twenty_four_description),
        checked = settings.twentyFourHour,
        enabled = editable,
        onChange = { onChange(settings.copy(twentyFourHour = it)) },
    )
}

/** Shown while the calendar can't be read; after repeated refusals it opens the app's Android settings. */
@Composable
private fun CalendarPermissionRow() {
    val context = LocalContext.current
    val activity = LocalActivity.current
    fun granted() = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) ==
        PackageManager.PERMISSION_GRANTED
    var allowed by remember { mutableStateOf(granted()) }
    var asked by rememberSaveable { mutableStateOf(false) }
    var blocked by rememberSaveable { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed = it
        // Refused again without a rationale: Android no longer shows its dialog. A dismissed first dialog also
        // has no rationale, so only a repeated request counts.
        blocked = !it && asked && activity != null &&
            !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.READ_CALENDAR)
        asked = true
    }
    LifecycleResumeEffect(Unit) {
        allowed = granted()
        onPauseOrDispose { }
    }
    if (allowed) return
    if (!blocked) {
        CompanionRow(stringResource(R.string.dial_next_event_allow), onClick = {
            permission.launch(Manifest.permission.READ_CALENDAR)
        })
        return
    }
    CompanionRow(stringResource(R.string.dial_next_event_app_settings), onClick = {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }, trailing = { CompanionIcon(CompanionSymbol.CHEVRON) })
}
