package io.github.jonassjoh.kronaby.android.ui.activity

import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jonassjoh.kronaby.android.R
import io.github.jonassjoh.kronaby.android.activity.ActivityController
import io.github.jonassjoh.kronaby.android.activity.StepSnapshot
import io.github.jonassjoh.kronaby.android.app.LabState
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionRow
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionSection
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionSwitchRow
import io.github.jonassjoh.kronaby.android.ui.designsystem.NumberStepper
import io.github.jonassjoh.kronaby.android.ui.designsystem.OfficialAppSwitch
import io.github.jonassjoh.kronaby.android.ui.designsystem.PageEditor
import io.github.jonassjoh.kronaby.android.ui.designsystem.PageTitle
import io.github.jonassjoh.kronaby.core.activity.StepGoal
import io.github.jonassjoh.kronaby.core.connection.SessionState
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.ChronoUnit

@Composable
internal fun rememberActivityEditor(controller: ActivityController, host: LabState): PageEditor {
    val state by controller.state.collectAsStateWithLifecycle()
    var goal by rememberSaveable(state.generation) { mutableStateOf(state.goal ?: StepGoal.DEFAULT) }
    var edited by rememberSaveable(state.generation) { mutableStateOf(false) }
    var managed by rememberSaveable(state.generation) { mutableStateOf(state.managed) }

    // A draft of its own: rewriting the field while it is typed in would throw the typed digits away.
    var typed by rememberSaveable(state.generation) { mutableStateOf(goal.toString()) }
    val typedGoal = if (managed) pendingTypedGoal(typed, goal) else null

    // An untouched default is not a saved goal; once stepped, even back to the default, Save sends it.
    val goalDirty = managed && goal != state.goal && (edited || state.goal != null)
    val sendsGoal = goalDirty || typedGoal != null
    val available = host.hasSelectedWatch && host.connection == SessionState.READY &&
        !host.busy && host.activeAction == null && !state.busy
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    LaunchedEffect(state.message) {
        state.message?.let {
            Toast.makeText(context, it, Toast.LENGTH_LONG).show()
            controller.clearMessage()
        }
    }
    return object : PageEditor {
        override val dirty = managed != state.managed || sendsGoal
        override val canSend = if (sendsGoal) {
            available && state.canSetGoal
        } else {
            host.hasSelectedWatch && !state.busy
        }

        override fun save(): Boolean {
            if (typedGoal != null && !StepGoal.valid(typedGoal)) {
                Toast.makeText(context, R.string.activity_invalid_goal, Toast.LENGTH_LONG).show()
                return false
            }

            if (!controller.setManaged(managed)) return false
            if (typedGoal != null) {
                goal = typedGoal
                edited = true
                return controller.saveGoal(typedGoal)
            }
            if (goalDirty) return controller.saveGoal(goal)
            Toast.makeText(context, R.string.saved, Toast.LENGTH_SHORT).show()
            return true
        }

        @Composable
        override fun Content() {
            PageTitle(stringResource(R.string.menu_activity))
            OfficialAppSwitch(
                stringResource(R.string.activity_managed),
                stringResource(R.string.managed_description),
                managed,
                enabled = host.hasSelectedWatch && !state.busy,
                onChange = { managed = it },
            )
            if (!managed) return
            when {
                !host.hasSelectedWatch -> Text(stringResource(R.string.select_watch_to_assign))
                host.connection != SessionState.READY -> Text(stringResource(R.string.schedule_connect))
                !state.canRead -> Text(stringResource(R.string.activity_unsupported))
            }
            CompanionSwitchRow(
                stringResource(R.string.activity_automatic),
                stringResource(R.string.activity_automatic_description),
                state.automaticCollection,
                enabled = host.hasSelectedWatch,
                onChange = { controller.setAutomaticCollection(it) },
            )
            CompanionSection(stringResource(R.string.activity_manual)) {
                CompanionRow(
                    stringResource(R.string.activity_refresh),
                    enabled = available && state.canRead,
                    onClick = { controller.refresh() },
                )
                CompanionRow(
                    stringResource(R.string.activity_import_history),
                    enabled = available && state.canRead,
                    onClick = { controller.importHistory() },
                )
            }
            if (state.busy) LinearProgressIndicator()
            val latest = state.observations.maxByOrNull { it.date }
            if (latest == null) {
                Text(stringResource(R.string.activity_no_readings))
            } else {
                CompanionSection(stringResource(R.string.activity_latest)) {
                    Text(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(latest.date))
                    Text(stringResource(R.string.activity_steps, latest.count))
                    Text(
                        stringResource(
                            R.string.activity_observed_at,
                            DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
                                .withLocale(locale).format(latest.observedAt.atZone(ZoneId.systemDefault())),
                        ),
                    )
                    state.goal?.let { savedGoal ->
                        Text(stringResource(R.string.activity_progress, latest.count, savedGoal))
                        LinearProgressIndicator(progress = { (latest.count.toFloat() / savedGoal).coerceIn(0f, 1f) })
                    }
                }
            }
            if (state.observations.size > 1) {
                CompanionSection(stringResource(R.string.activity_chart)) { StepChart(state.observations, state.goal) }
            }
            CompanionSection(stringResource(R.string.activity_goal)) {
                NumberStepper(
                    label = stringResource(R.string.activity_goal),
                    value = goal,
                    range = StepGoal.RANGE,
                    step = StepGoal.INTERVAL,
                    enabled = host.hasSelectedWatch && !state.busy,
                ) {
                    goal = it
                    edited = true
                    typed = it.toString()
                }
                // Type the goal directly; Save checks it and takes it over.
                androidx.compose.material3.OutlinedTextField(
                    value = typed,
                    onValueChange = { text -> typed = typedGoalText(text) },
                    label = { Text(stringResource(R.string.activity_goal_type)) },
                    singleLine = true,
                    enabled = host.hasSelectedWatch && !state.busy,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = androidx.compose.ui.text.input.KeyboardType.Number,
                    ),
                )
                if (host.connection == SessionState.READY && !state.canSetGoal) {
                    Text(stringResource(R.string.activity_goal_unsupported))
                }
            }
            if (state.observations.size > 1) {
                CompanionSection(stringResource(R.string.activity_history)) {
                    state.observations.filterNot { it == latest }.forEach { reading ->
                        CompanionRow(
                            DateTimeFormatter.ofLocalizedDate(
                                FormatStyle.MEDIUM,
                            ).withLocale(locale).format(reading.date),
                            subtitle = stringResource(R.string.activity_steps, reading.count),
                        )
                    }
                }
            }
        }
    }
}

/** What the goal field keeps of [input]: its digits, exactly as typed. */
internal fun typedGoalText(input: String): String = input.filter(Char::isDigit).take(TYPED_GOAL_DIGITS)

/** The typed number that Save takes over as the goal, or null when the field is empty or repeats [goal]. */
internal fun pendingTypedGoal(typed: String, goal: Int): Int? = typed.toIntOrNull()?.takeIf { it != goal }

/**
 * The last two weeks of readings as bars, one per day (a day without a reading leaves a gap), with the step goal
 * as a line and the average of the last seven days with a reading.
 */
@Composable
private fun StepChart(readings: List<StepSnapshot>, goal: Int?) {
    val newest = readings.maxOf { it.date }
    val days = readings.filter { ChronoUnit.DAYS.between(it.date, newest) < CHART_DAYS }
    val top = maxOf(days.maxOf { it.count }, goal ?: 0, 1)
    val bar = MaterialTheme.colorScheme.primary
    val reached = MaterialTheme.colorScheme.tertiary
    val line = MaterialTheme.colorScheme.outline
    Canvas(
        Modifier.fillMaxWidth().height(ChartHeight),
    ) {
        val slot = size.width / CHART_DAYS
        days.forEach { day ->
            val index = CHART_DAYS - 1 - ChronoUnit.DAYS.between(day.date, newest).toInt()
            val height = size.height * day.count / top
            drawRect(
                color = if (goal != null && day.count >= goal) reached else bar,
                topLeft = Offset(index * slot + slot * BAR_INSET, size.height - height),
                size = Size(slot * (1 - 2 * BAR_INSET), height),
            )
        }
        if (goal != null) {
            val y = size.height * (1 - goal.toFloat() / top)
            drawLine(
                line,
                Offset(0f, y),
                Offset(size.width, y),
                strokeWidth = GOAL_LINE_WIDTH,
            )
        }
    }
    val week = readings.sortedByDescending { it.date }.take(WEEK)
    Text(stringResource(R.string.activity_average, week.sumOf { it.count } / week.size, week.size))
}

private const val TYPED_GOAL_DIGITS = 5
private const val CHART_DAYS = 14
private const val WEEK = 7
private const val BAR_INSET = 0.15f
private const val GOAL_LINE_WIDTH = 2f
private val ChartHeight = 120.dp
