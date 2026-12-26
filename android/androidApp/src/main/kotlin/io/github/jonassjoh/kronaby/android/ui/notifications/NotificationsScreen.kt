package io.github.jonassjoh.kronaby.android.ui.notifications

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jonassjoh.kronaby.android.R
import io.github.jonassjoh.kronaby.android.app.KronabyApplication
import io.github.jonassjoh.kronaby.android.notifications.InstalledApp
import io.github.jonassjoh.kronaby.android.notifications.InstalledAppRepository
import io.github.jonassjoh.kronaby.android.notifications.NotificationAccess
import io.github.jonassjoh.kronaby.android.notifications.NotificationOutcome
import io.github.jonassjoh.kronaby.android.notifications.NotificationRelay
import io.github.jonassjoh.kronaby.android.notifications.NotificationResult
import io.github.jonassjoh.kronaby.android.notifications.phoneStateAccess
import io.github.jonassjoh.kronaby.android.ui.designsystem.BlockHeading
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionIcon
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionRow
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionStyle
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionSwitchRow
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionSymbol
import io.github.jonassjoh.kronaby.android.ui.designsystem.NumberStepper
import io.github.jonassjoh.kronaby.android.ui.designsystem.OutlinedBlock
import io.github.jonassjoh.kronaby.android.ui.designsystem.PageTitle
import io.github.jonassjoh.kronaby.android.ui.designsystem.SectionLabel
import io.github.jonassjoh.kronaby.android.ui.designsystem.TimeSetting
import io.github.jonassjoh.kronaby.android.ui.designsystem.WeekdaySetting
import io.github.jonassjoh.kronaby.android.ui.designsystem.pageItem
import io.github.jonassjoh.kronaby.android.ui.designsystem.pageItems
import io.github.jonassjoh.kronaby.android.ui.dial.DialChoice
import io.github.jonassjoh.kronaby.android.ui.shell.LocalUndo
import io.github.jonassjoh.kronaby.android.ui.watch.clockTime
import io.github.jonassjoh.kronaby.android.ui.watch.dayAndTime
import io.github.jonassjoh.kronaby.core.notifications.HandTarget
import io.github.jonassjoh.kronaby.core.notifications.NotificationSettings
import io.github.jonassjoh.kronaby.core.notifications.RuleScope
import io.github.jonassjoh.kronaby.core.notifications.TextFilter
import io.github.jonassjoh.kronaby.core.protocol.VibrationPattern
import kotlinx.coroutines.CancellationException

private val NotificationItemGap = 4.dp

@Composable
internal fun NotificationsScreen(
    relay: NotificationRelay,
    header: @Composable () -> Unit,
    foregroundOnly: Boolean = false,
    onBackgroundSetup: () -> Unit = {},
) {
    val context = LocalContext.current
    val repository = remember(context) { InstalledAppRepository(context) }
    // The list read on an earlier visit is shown at once and then refreshed in place.
    var apps by remember { mutableStateOf(repository.cached.orEmpty()) }
    val settings by relay.settings.collectAsStateWithLifecycle()
    val connected by relay.connected.collectAsStateWithLifecycle()
    val outcomes by relay.outcomes.collectAsStateWithLifecycle()
    val undo = LocalUndo.current
    val resources = LocalResources.current
    val drafts = settings.apps
    var granted by remember { mutableStateOf(NotificationAccess.granted(context)) }
    // Set while Android's notification-access screen is open, so forwarding turns on only once access is granted.
    var enableAfterAccess by rememberSaveable { mutableStateOf(false) }
    var phoneGranted by remember { mutableStateOf(phoneStateAccess(context)) }
    val phonePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        phoneGranted = allowed
        relay.configure(relay.settings.value.copy(callsEnabled = allowed))
        if (!allowed) Toast.makeText(context, R.string.notification_phone_required, Toast.LENGTH_SHORT).show()
    }
    var query by rememberSaveable { mutableStateOf("") }
    var expanded by rememberSaveable { mutableStateOf(emptySet<String>().toList()) }
    // Selected apps by their number, lowest first. The order stands still while a block is open, so the app being
    // edited does not jump away when its number changes.
    val shownOrder = remember { mutableListOf<String>() }
    if (expanded.isEmpty() || shownOrder.isEmpty()) {
        shownOrder.clear()
        shownOrder += apps.filter { it.packageName in drafts }.sortedBy { drafts.getValue(it.packageName) }
            .map { it.packageName }
    }
    var loading by remember { mutableStateOf(apps.isEmpty()) }
    var failed by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) refresh++ }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(repository, refresh) {
        granted = NotificationAccess.granted(context)
        if (enableAfterAccess && granted) relay.configure(relay.settings.value.copy(enabled = true))
        enableAfterAccess = false
        if (granted && relay.settings.value.enabled && !relay.connected.value) {
            NotificationListenerService.requestRebind(NotificationAccess.component(context))
        }
        phoneGranted = phoneStateAccess(context)
        // Only the first load replaces the list with a placeholder; later ones must not make the page jump.
        loading = apps.isEmpty()
        failed = false
        try {
            apps = repository.load()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            failed = apps.isEmpty()
        } finally {
            loading = false
        }
    }
    fun update(app: InstalledApp, number: Int?) {
        val name = app.packageName
        relay.configure(
            when {
                number == null -> settings.withoutApp(name)

                // Newly added: nothing set for it at an earlier time on the list comes back with it.
                name !in drafts -> settings.withoutApp(name).copy(apps = drafts + (name to number))

                else -> settings.copy(apps = drafts + (name to number))
            },
        )
    }
    fun setForwarding(enabled: Boolean) {
        if (!enabled || granted) {
            relay.configure(settings.copy(enabled = enabled))
            return
        }

        try {
            context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            enableAfterAccess = true
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, R.string.notification_access_unavailable, Toast.LENGTH_SHORT).show()
        }
    }
    fun updateQuiet(start: Int, end: Int) {
        if (start == end) {
            Toast.makeText(context, R.string.notification_quiet_invalid, Toast.LENGTH_SHORT).show()
        } else {
            relay.configure(settings.copy(quietHours = settings.quietHours.copy(startMinute = start, endMinute = end)))
        }
    }
    // Keep the list position when coming back to this page, like CompanionPage does.
    val listState = rememberLazyListState(NotificationScroll.index, NotificationScroll.offset)
    DisposableEffect(listState) {
        onDispose {
            NotificationScroll.index = listState.firstVisibleItemIndex
            NotificationScroll.offset = listState.firstVisibleItemScrollOffset
        }
    }
    LazyColumn(
        Modifier.fillMaxWidth(),
        state = listState,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = CompanionStyle.pageInset),
        verticalArrangement = Arrangement.spacedBy(NotificationItemGap),
    ) {
        item(key = "watch-header") { header() }
        pageItem {
            Column(Modifier.padding(vertical = CompanionStyle.pageInset)) {
                PageTitle(stringResource(R.string.menu_notifications))
            }
        }
        pageItem {
            val forwarding = settings.enabled && granted
            CompanionSwitchRow(
                stringResource(R.string.notification_forward),
                when {
                    !granted -> stringResource(R.string.notification_access_required)
                    forwarding && !connected -> stringResource(R.string.notification_listener_waiting)
                    else -> ""
                },
                forwarding,
                onChange = ::setForwarding,
            )
            // A pause holds calls back too, so it shows whenever either is forwarded.
            if (forwarding || settings.callsEnabled) PauseRow(relay, settings)
            if (forwarding && foregroundOnly) {
                CompanionRow(
                    stringResource(R.string.notification_foreground_only),
                    subtitle = stringResource(R.string.notification_foreground_only_description),
                    onClick = onBackgroundSetup,
                    trailing = { CompanionIcon(CompanionSymbol.CHEVRON) },
                )
            }
            CompanionSwitchRow(stringResource(R.string.notification_follow_dnd), "", settings.followPhoneDnd) {
                relay.configure(settings.copy(followPhoneDnd = it))
            }
            CompanionSwitchRow(
                stringResource(R.string.notification_skip_in_use),
                stringResource(R.string.notification_skip_in_use_description),
                settings.skipWhilePhoneInUse,
            ) {
                relay.configure(settings.copy(skipWhilePhoneInUse = it))
            }
            CompanionSwitchRow(
                stringResource(R.string.notification_include_silent),
                "",
                settings.includeSilent,
            ) {
                relay.configure(settings.copy(includeSilent = it))
            }
            CompanionSwitchRow(
                stringResource(R.string.notification_quiet_hours),
                stringResource(R.string.notification_quiet_explanation),
                settings.quietHours.enabled,
            ) {
                relay.configure(settings.copy(quietHours = settings.quietHours.copy(enabled = it)))
            }
            NumberStepper(
                label = stringResource(R.string.notification_hand_seconds),
                value = settings.handSeconds,
                range = NotificationSettings.HAND_SECONDS_RANGE,
            ) { relay.configure(settings.copy(handSeconds = it)) }
            CompanionSwitchRow(
                stringResource(R.string.notification_remind),
                stringResource(R.string.notification_remind_description),
                settings.remindMinutes != 0,
            ) { on ->
                relay.configure(
                    settings.copy(remindMinutes = if (on) NotificationSettings.DEFAULT_REMIND_MINUTES else 0),
                )
            }
            if (settings.remindMinutes != 0) {
                NumberStepper(
                    label = stringResource(R.string.notification_remind_minutes),
                    value = settings.remindMinutes,
                    range = NotificationSettings.REMIND_MINUTES_RANGE,
                ) { relay.configure(settings.copy(remindMinutes = it)) }
                NumberStepper(
                    label = stringResource(R.string.notification_remind_times),
                    value = settings.remindTimes,
                    range = NotificationSettings.REMIND_TIMES_RANGE,
                ) { relay.configure(settings.copy(remindTimes = it)) }
            }
            val application = LocalContext.current.applicationContext as? KronabyApplication
            if (application != null && application.runtimes.size > 1) {
                var wornOnly by remember { mutableStateOf(application.notificationsOnWornWatchOnly) }
                CompanionSwitchRow(
                    stringResource(R.string.notification_worn_only),
                    stringResource(R.string.notification_worn_only_description),
                    wornOnly,
                ) {
                    application.notificationsOnWornWatchOnly = it
                    wornOnly = it
                }
            }
            if (settings.quietHours.enabled) {
                SectionLabel(stringResource(R.string.notification_quiet_days))
                WeekdaySetting(settings.quietHours.weekdayMask) { mask ->
                    relay.configure(settings.copy(quietHours = settings.quietHours.copy(weekdayMask = mask)))
                }
                if (settings.quietHours.weekdayMask == 0 ||
                    settings.quietHours.startMinute > settings.quietHours.endMinute
                ) {
                    Text(
                        stringResource(
                            if (settings.quietHours.weekdayMask == 0) {
                                R.string.notification_quiet_no_days
                            } else {
                                R.string.notification_quiet_overnight
                            },
                        ),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                TimeSetting(stringResource(R.string.notification_quiet_start), settings.quietHours.startMinute) {
                    updateQuiet(it, settings.quietHours.endMinute)
                }
                TimeSetting(stringResource(R.string.notification_quiet_end), settings.quietHours.endMinute) {
                    updateQuiet(settings.quietHours.startMinute, it)
                }
            }
        }
        pageItem {
            SectionLabel(
                stringResource(R.string.notification_calls),
                Modifier.padding(top = CompanionStyle.sectionGap - NotificationItemGap),
            )
            CompanionSwitchRow(
                stringResource(R.string.notification_forward_calls),
                stringResource(R.string.notification_calls_description),
                settings.callsEnabled,
            ) { enabled ->
                if (enabled && !phoneGranted) {
                    phonePermission.launch(Manifest.permission.READ_PHONE_STATE)
                } else {
                    relay.configure(settings.copy(callsEnabled = enabled))
                }
            }
            if (settings.callsEnabled) {
                if (!phoneGranted) {
                    CompanionRow(
                        stringResource(R.string.notification_phone_required),
                        onClick = { phonePermission.launch(Manifest.permission.READ_PHONE_STATE) },
                    )
                }
                NumberStepper(
                    label = stringResource(R.string.notification_pulse_label),
                    value = settings.callPulses,
                    range = NotificationSettings.PULSE_RANGE,
                ) { relay.configure(settings.copy(callPulses = it)) }
                NumberStepper(
                    label = stringResource(R.string.notification_hour_hand),
                    value = settings.callHourHand,
                    range = NotificationSettings.CALL_HAND_RANGE,
                ) { relay.configure(settings.copy(callHourHand = it)) }
                NumberStepper(
                    label = stringResource(R.string.notification_minute_hand),
                    value = settings.callMinuteHand,
                    range = NotificationSettings.CALL_HAND_RANGE,
                ) { relay.configure(settings.copy(callMinuteHand = it)) }
                BlockHeading(stringResource(R.string.notification_block_people))
                CallRulesEditor(settings, relay, granted)
            }
        }
        pageItem {
            SectionLabel(
                stringResource(R.string.notification_selected),
                Modifier.padding(top = CompanionStyle.sectionGap - NotificationItemGap),
            )
        }
        val selected = apps.filter { it.packageName in drafts }.sortedBy { app ->
            shownOrder.indexOf(app.packageName).takeIf { it >= 0 } ?: Int.MAX_VALUE
        }
        if (selected.isEmpty()) pageItem { CompanionRow(stringResource(R.string.notification_none), muted = true) }
        pageItems(selected, key = { "selected:${it.packageName}" }) { app ->
            val pulses = drafts.getValue(app.packageName)
            val open = app.packageName in expanded
            val showsHands = app.packageName !in settings.handsOff
            OutlinedBlock {
                // Collapsed by default; the row shows hands on a mini dial, pulses as dots and a summary.
                CompanionRow(
                    app.label,
                    subtitle = appSummary(app, settings, pulses),
                    leading = { AppIcon(app) },
                    onClick = {
                        expanded = if (open) expanded - app.packageName else expanded + app.packageName
                    },
                    trailing = {
                        if (showsHands) HandsPreview(HandTarget(pulses, settings.hands[app.packageName]?.minute))
                        CompanionIcon(if (open) CompanionSymbol.CLOSE else CompanionSymbol.CHEVRON_DOWN)
                    },
                )
                if (!open) return@OutlinedBlock
                BlockHeading(stringResource(R.string.notification_block_vibration))
                // One number per app: the watch pulses that many times and, unless switched off, the hour hand
                // points to it.
                NumberStepper(
                    label = stringResource(R.string.notification_number_label),
                    value = pulses,
                    range = NotificationSettings.NUMBER_RANGE,
                    description = if (showsHands) {
                        pluralStringResource(R.plurals.notification_number, pulses, pulses, pulses)
                    } else {
                        pluralStringResource(R.plurals.notification_number_pulses, pulses, pulses)
                    },
                ) { update(app, it) }
                PatternEditor(app, settings, relay)
                BlockHeading(stringResource(R.string.notification_block_hands))
                CompanionSwitchRow(stringResource(R.string.notification_show_hands), "", showsHands) { shown ->
                    relay.configure(
                        settings.copy(
                            handsOff = if (shown) {
                                settings.handsOff - app.packageName
                            } else {
                                settings.handsOff + app.packageName
                            },
                        ),
                    )
                }
                // The minute hand and the rules that move it mean nothing to an app that only pulses.
                if (showsHands) {
                    MinuteStepper(settings.hands[app.packageName]?.minute) { minute ->
                        relay.configure(
                            settings.copy(
                                hands = if (minute == null) {
                                    settings.hands - app.packageName
                                } else {
                                    settings.hands + (app.packageName to HandTarget(pulses, minute))
                                },
                            ),
                        )
                    }
                    BlockHeading(stringResource(R.string.notification_block_people))
                    PeopleEditor(app, pulses, settings, relay)
                }
                BlockHeading(stringResource(R.string.notification_block_filter))
                TextFilterEditor(app, settings, relay)
                BlockHeading(stringResource(R.string.notification_block_check))
                CompanionRow(
                    stringResource(R.string.notification_last),
                    subtitle = outcomes[app.packageName]?.let { outcomeLabel(it) }
                        ?: stringResource(R.string.notification_last_none),
                )
                CompanionRow(
                    stringResource(R.string.notification_test),
                    onClick = { relay.test(app.packageName, refused = testRefused(context)) },
                )
                CompanionRow(
                    stringResource(R.string.notification_remove, app.label),
                    onClick = {
                        val saved = settings
                        update(app, null)
                        undo.offer(resources.getString(R.string.undo_removed, app.label)) {
                            relay.configure(relay.settings.value.withAppFrom(saved, app.packageName))
                        }
                    },
                    trailing = { CompanionIcon(CompanionSymbol.CLOSE) },
                )
            }
        }
        pageItem {
            SectionLabel(
                stringResource(R.string.notification_apps),
                Modifier.padding(top = CompanionStyle.sectionGap - NotificationItemGap),
            )
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text(stringResource(R.string.notification_search)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            )
        }
        when {
            loading -> pageItem { Text(stringResource(R.string.notification_loading)) }

            failed -> pageItem {
                CompanionRow(stringResource(R.string.notification_load_failed), onClick = { refresh++ })
            }

            else -> {
                val available = apps.filter {
                    it.canNotify && it.packageName !in drafts && (
                        it.label.contains(query, ignoreCase = true) ||
                            it.packageName.contains(query, ignoreCase = true)
                        )
                }
                if (available.isEmpty()) pageItem { Text(stringResource(R.string.notification_no_apps)) }
                pageItems(available, key = { "available:${it.packageName}" }) { app ->
                    CompanionRow(
                        app.label,
                        leading = { AppIcon(app) },
                        onClick = { update(app, settings.freeNumber()) },
                        trailing = { CompanionIcon(CompanionSymbol.PLUS) },
                    )
                }
            }
        }
        pageItem {
            SectionLabel(
                stringResource(R.string.notification_other),
                Modifier.padding(top = CompanionStyle.sectionGap - NotificationItemGap),
            )
            CompanionRow(
                stringResource(R.string.notification_contacts),
                subtitle = stringResource(R.string.action_planned),
                enabled = false,
            )
        }
    }
}

/** The minute hand's number 1–12; 0 leaves it on 12. The hour hand always shows the app's number. */
@Composable
private fun MinuteStepper(minute: Int?, onChange: (Int?) -> Unit) {
    NumberStepper(
        label = stringResource(R.string.notification_minute_number),
        value = minute ?: 0,
        range = 0..12,
    ) { value -> onChange(value.takeIf { it > 0 }) }
}

/**
 * Rules of one app: a name (sender, chat, mail account) or a word, looked for in the names, the text or both, as
 * plain text or as a regular expression, each with its own minute hand.
 * Listed by the minute hand's number; the order is kept while the block is open, so a row does not jump away
 * from under the finger.
 */
@Composable
private fun PeopleEditor(app: InstalledApp, number: Int, settings: NotificationSettings, relay: NotificationRelay) {
    val people = settings.people[app.packageName].orEmpty()
    var name by rememberSaveable(app.packageName) { mutableStateOf("") }
    var order by remember(app.packageName) { mutableStateOf(NotificationSettings.sorted(people).keys.toList()) }
    val scopes = settings.ruleScopes[app.packageName].orEmpty()
    val expressions = settings.regexRules[app.packageName].orEmpty()
    val context = LocalContext.current
    val undo = LocalUndo.current
    val resources = LocalResources.current
    fun save(
        updated: Map<String, HandTarget>,
        updatedScopes: Map<String, RuleScope> = scopes,
        updatedExpressions: Set<String> = expressions,
    ) {
        val kept = updatedScopes.filterKeys { it in updated }
        val keptExpressions = updatedExpressions.filter { it in updated }.toSet()
        relay.configure(
            settings.copy(
                people = if (updated.isEmpty()) {
                    settings.people - app.packageName
                } else {
                    settings.people + (app.packageName to updated)
                },
                ruleScopes = if (kept.isEmpty()) {
                    settings.ruleScopes - app.packageName
                } else {
                    settings.ruleScopes + (app.packageName to kept)
                },
                regexRules = if (keptExpressions.isEmpty()) {
                    settings.regexRules - app.packageName
                } else {
                    settings.regexRules + (app.packageName to keptExpressions)
                },
            ),
        )
    }
    Text(stringResource(R.string.notification_rules_guide), style = MaterialTheme.typography.bodySmall)
    (order.filter { it in people } + (people.keys - order.toSet())).forEach { person ->
        val target = people.getValue(person)
        OutlinedBlock(nested = true) {
            CompanionRow(
                person,
                subtitle = stringResource(R.string.notification_person_hands, target.minute ?: 12),
                trailing = {
                    HandsPreview(HandTarget(number, target.minute))
                    SymbolButton(stringResource(R.string.notification_remove, person), CompanionSymbol.CLOSE) {
                        val scope = scopes[person]
                        val regex = person in expressions
                        save(people - person)
                        undo.offer(resources.getString(R.string.undo_removed, person)) {
                            val current = relay.settings.value
                            val name = app.packageName
                            if (name in current.apps) {
                                relay.configure(
                                    current.copy(
                                        people =
                                        current.people +
                                            (name to (current.people[name].orEmpty() + (person to target))),
                                        ruleScopes = if (scope == null) {
                                            current.ruleScopes
                                        } else {
                                            current.ruleScopes +
                                                (name to (current.ruleScopes[name].orEmpty() + (person to scope)))
                                        },
                                        regexRules = if (regex) {
                                            current.regexRules +
                                                (name to (current.regexRules[name].orEmpty() + person))
                                        } else {
                                            current.regexRules
                                        },
                                    ),
                                )
                            }
                        }
                    }
                },
            )
            MinuteStepper(target.minute) { minute -> save(people + (person to HandTarget(number, minute))) }
            DialChoice(
                stringResource(R.string.notification_rule_scope),
                scopes[person] ?: RuleScope.BOTH,
                RuleScope.entries,
                { scope ->
                    stringResource(
                        when (scope) {
                            RuleScope.BOTH -> R.string.notification_rule_scope_both
                            RuleScope.NAME -> R.string.notification_rule_scope_name
                            RuleScope.TEXT -> R.string.notification_rule_scope_text
                        },
                    )
                },
                enabled = true,
            ) { scope -> save(people, scopes + (person to scope)) }
            CompanionSwitchRow(
                stringResource(R.string.notification_rule_regex),
                stringResource(R.string.notification_rule_regex_letters),
                person in expressions,
            ) { regex ->
                if (regex && !NotificationSettings.validExpression(person)) {
                    Toast.makeText(context, R.string.notification_rule_invalid, Toast.LENGTH_SHORT).show()
                } else {
                    save(people, updatedExpressions = if (regex) expressions + person else expressions - person)
                }
            }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text(stringResource(R.string.notification_person_add)) },
            singleLine = true,
            modifier = Modifier.weight(1f),
        )
        SymbolButton(stringResource(R.string.notification_person_add), CompanionSymbol.PLUS) {
            val trimmed = name.trim()
            // A new rule is plain text; its switch makes it a regular expression.
            if (trimmed.isNotEmpty() && trimmed !in people) {
                val minute = NotificationSettings.freeMinute(people, settings.hands[app.packageName])
                val updated = people + (trimmed to HandTarget(number, minute))
                save(updated)
                order = NotificationSettings.sorted(updated).keys.toList()
                name = ""
            }
        }
    }
    if (people.isNotEmpty()) RuleTester(app, number, settings, relay)
}

/**
 * Tries the app's rules and text filter on a made-up notification: which rule moves the minute hand, and whether
 * the text filter lets it through. What is typed here is not saved.
 */
@Composable
private fun RuleTester(app: InstalledApp, number: Int, settings: NotificationSettings, relay: NotificationRelay) {
    var name by rememberSaveable(app.packageName) { mutableStateOf("") }
    var text by rememberSaveable(app.packageName) { mutableStateOf("") }
    val context = LocalContext.current
    BlockHeading(stringResource(R.string.notification_tester))
    OutlinedTextField(
        value = name,
        onValueChange = { name = it.take(MAX_FILTER) },
        label = { Text(stringResource(R.string.notification_tester_name)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = text,
        onValueChange = { text = it.take(MAX_FILTER) },
        label = { Text(stringResource(R.string.notification_tester_text)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    if (name.isBlank() && text.isBlank()) return
    val rule = remember(name, text, settings) { relay.ruleFor(app.packageName, listOf(name), text) }
    val hands = settings.handsWith(app.packageName, rule) ?: return
    val filter = settings.textFilters[app.packageName]
    val blocked = filter != null && !filter.empty && !filter.allows(name + "\n" + text)
    CompanionRow(
        rule?.let { stringResource(R.string.notification_tester_rule, it) }
            ?: stringResource(R.string.notification_tester_none),
        subtitle = listOfNotNull(
            stringResource(R.string.notification_person_hands, hands.minute ?: 12),
            stringResource(R.string.notification_tester_filtered).takeIf { blocked },
        ).joinToString(" · "),
        onClick = { relay.test(app.packageName, hands.minute ?: 12, testRefused(context)) },
        trailing = { HandsPreview(HandTarget(number, hands.minute)) },
    )
}

/** Says why a test did not reach the watch. A busy watch is waited for first, so this can come seconds later. */
private fun testRefused(context: Context): (NotificationResult) -> Unit = { result ->
    val reason = when (result) {
        NotificationResult.NOT_CONNECTED -> R.string.notification_test_not_connected
        NotificationResult.NO_VIBRATION -> R.string.outcome_no_vibration
        else -> R.string.notification_test_busy
    }
    Toast.makeText(context, reason, Toast.LENGTH_SHORT).show()
}

/** Forwarding paused for a while, or the choice of how long to pause it. */
@Composable
private fun PauseRow(relay: NotificationRelay, settings: NotificationSettings) {
    val context = LocalContext.current
    // Redrawn when the pause runs out.
    var checked by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(settings.pausedUntil) {
        checked = System.currentTimeMillis()
        val left = settings.pausedUntil - checked
        if (left > 0) {
            kotlinx.coroutines.delay(left + PAUSE_END_MARGIN_MILLIS)
            checked = System.currentTimeMillis()
        }
    }
    if (settings.paused(checked)) {
        CompanionRow(
            stringResource(R.string.notification_paused_until, clockTime(context, settings.pausedUntil)),
            subtitle = stringResource(R.string.notification_pause_end),
            onClick = relay::resume,
        )
        return
    }
    DialChoice(
        stringResource(R.string.notification_pause),
        0,
        listOf(0) + PAUSE_MINUTES + UNTIL_MORNING,
        { minutes ->
            when {
                minutes == 0 -> stringResource(R.string.notification_pause_off)

                minutes == UNTIL_MORNING -> stringResource(R.string.notification_pause_morning)

                minutes < MINUTES_PER_HOUR -> stringResource(R.string.notification_pause_minutes, minutes)

                else -> pluralStringResource(
                    R.plurals.notification_pause_hours,
                    minutes / MINUTES_PER_HOUR,
                    minutes / MINUTES_PER_HOUR,
                )
            }
        },
        enabled = true,
    ) { minutes ->
        when (minutes) {
            0 -> Unit
            UNTIL_MORNING -> relay.pause(minutesUntilMorning(java.time.ZonedDateTime.now()))
            else -> relay.pause(minutes)
        }
    }
}

private val PAUSE_MINUTES = listOf(30, 60, 120, 240, 480)
private const val UNTIL_MORNING = -1
private const val MORNING_HOUR = 6
private const val MINUTES_PER_HOUR = 60
private const val PAUSE_END_MARGIN_MILLIS = 500L

/** Minutes until the clock next shows [MORNING_HOUR]; a night in which the clocks change is as long as it is. */
internal fun minutesUntilMorning(now: java.time.ZonedDateTime): Int {
    val today = now.toLocalDate().atTime(MORNING_HOUR, 0).atZone(now.zone)
    val morning = if (now.isBefore(today)) today else today.plusDays(1)
    return java.time.Duration.between(now, morning).toMinutes().toInt().coerceAtLeast(1)
}

/** "14:32 · Forwarded · rule Anna" */
@Composable
private fun outcomeLabel(outcome: NotificationOutcome): String = listOfNotNull(
    dayAndTime(LocalContext.current, outcome.atMillis),
    stringResource(
        when (outcome.result) {
            NotificationResult.FORWARDED -> R.string.outcome_forwarded
            NotificationResult.FORWARDING_OFF -> R.string.outcome_off
            NotificationResult.PAUSED -> R.string.outcome_paused
            NotificationResult.PHONE_DND -> R.string.outcome_dnd
            NotificationResult.QUIET_HOURS -> R.string.outcome_quiet_hours
            NotificationResult.PHONE_IN_USE -> R.string.outcome_in_use
            NotificationResult.SILENT -> R.string.outcome_silent
            NotificationResult.TEXT_FILTER -> R.string.outcome_text_filter
            NotificationResult.TOO_SOON -> R.string.outcome_too_soon
            NotificationResult.NOT_CONNECTED -> R.string.outcome_not_connected
            NotificationResult.NOT_WORN -> R.string.outcome_not_worn
            NotificationResult.WATCH_PROFILE -> R.string.outcome_watch_profile
            NotificationResult.NO_VIBRATION -> R.string.outcome_no_vibration
            NotificationResult.NO_ACCESS -> R.string.notification_access_required
            NotificationResult.NO_LISTENER -> R.string.notification_listener_waiting
            NotificationResult.WATCH_BUSY, NotificationResult.CONNECTION_CHANGED -> R.string.outcome_busy
        },
    ),
    outcome.rule?.let { stringResource(R.string.notification_tester_rule, it) },
).joinToString(" · ")

/** [name]'s number and everything set for it, taken from [saved], for undoing its removal. */
internal fun NotificationSettings.withAppFrom(saved: NotificationSettings, name: String): NotificationSettings {
    val number = saved.apps[name] ?: return this
    return copy(
        apps = apps + (name to number),
        hands = saved.hands[name]?.let { hands + (name to it) } ?: hands,
        people = saved.people[name]?.let { people + (name to it) } ?: people,
        handsOff = if (name in saved.handsOff) handsOff + name else handsOff - name,
        ruleScopes = saved.ruleScopes[name]?.let { ruleScopes + (name to it) } ?: ruleScopes,
        regexRules = saved.regexRules[name]?.let { regexRules + (name to it) } ?: regexRules,
        textFilters = saved.textFilters[name]?.let { textFilters + (name to it) } ?: textFilters,
        patterns = saved.patterns[name]?.let { patterns + (name to it) } ?: patterns,
    )
}

/**
 * Rules for calls: the caller's name (or number), as plain text or as a regular expression, with its own minute
 * hand, and a field to try a name on them. Listed by the minute hand's number; like an app's rules they keep
 * their order while they are on screen.
 */
@Composable
private fun CallRulesEditor(settings: NotificationSettings, relay: NotificationRelay, accessGranted: Boolean) {
    val rules = settings.callRules
    val expressions = settings.callRegexRules
    var rule by rememberSaveable { mutableStateOf("") }
    var caller by rememberSaveable { mutableStateOf("") }
    var order by remember { mutableStateOf(NotificationSettings.sortedCallRules(rules).keys.toList()) }
    val context = LocalContext.current
    val undo = LocalUndo.current
    val resources = LocalResources.current
    Text(
        stringResource(
            if (accessGranted) R.string.notification_call_rules_guide else R.string.notification_call_rules_access,
        ),
        style = MaterialTheme.typography.bodySmall,
    )
    (order.filter { it in rules } + (rules.keys - order.toSet())).forEach { expression ->
        val minute = rules.getValue(expression)
        OutlinedBlock(nested = true) {
            CompanionRow(
                expression,
                subtitle = stringResource(R.string.notification_person_hands, minute),
                trailing = {
                    HandsPreview(HandTarget.of(settings.callHourHand.takeIf { it != 0 }, minute))
                    SymbolButton(stringResource(R.string.notification_remove, expression), CompanionSymbol.CLOSE) {
                        val regex = expression in expressions
                        relay.configure(
                            settings.copy(callRules = rules - expression, callRegexRules = expressions - expression),
                        )
                        undo.offer(resources.getString(R.string.undo_removed, expression)) {
                            val current = relay.settings.value
                            relay.configure(
                                current.copy(
                                    callRules = current.callRules + (expression to minute),
                                    callRegexRules = if (regex) {
                                        current.callRegexRules + expression
                                    } else {
                                        current.callRegexRules
                                    },
                                ),
                            )
                        }
                    }
                },
            )
            NumberStepper(
                label = stringResource(R.string.notification_minute_number),
                value = minute,
                range = HandTarget.NUMBERS,
            ) { relay.configure(settings.copy(callRules = rules + (expression to it))) }
            CompanionSwitchRow(
                stringResource(R.string.notification_rule_regex),
                stringResource(R.string.notification_rule_regex_letters),
                expression in expressions,
            ) { regex ->
                if (regex && !NotificationSettings.validExpression(expression)) {
                    Toast.makeText(context, R.string.notification_rule_invalid, Toast.LENGTH_SHORT).show()
                } else {
                    relay.configure(
                        settings.copy(
                            callRegexRules = if (regex) expressions + expression else expressions - expression,
                        ),
                    )
                }
            }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = rule,
            onValueChange = { rule = it },
            label = { Text(stringResource(R.string.notification_person_add)) },
            singleLine = true,
            modifier = Modifier.weight(1f),
        )
        SymbolButton(stringResource(R.string.notification_person_add), CompanionSymbol.PLUS) {
            val trimmed = rule.trim()
            // A new rule is plain text; its switch makes it a regular expression.
            if (trimmed.isNotEmpty() && trimmed !in rules) {
                val minute = NotificationSettings.freeCallMinute(rules, settings.callMinuteHand)
                val updated = rules + (trimmed to minute)
                relay.configure(settings.copy(callRules = updated))
                order = NotificationSettings.sortedCallRules(updated).keys.toList()
                rule = ""
            }
        }
    }
    if (rules.isEmpty()) return
    OutlinedTextField(
        value = caller,
        onValueChange = { caller = it.take(MAX_FILTER) },
        label = { Text(stringResource(R.string.notification_tester_caller)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    if (caller.isBlank()) return
    val fits = remember(caller, settings) { relay.callRuleFor(listOf(caller)) }
    val hands = settings.callHandsWith(fits)
    CompanionRow(
        fits?.let { stringResource(R.string.notification_tester_rule, it) }
            ?: stringResource(R.string.notification_tester_none),
        subtitle = hands?.minute?.let { stringResource(R.string.notification_person_hands, it) },
        trailing = { HandsPreview(hands) },
    )
}

/** A vibration pattern instead of plain pulses — a preset or "on,off,on" in milliseconds. */
@Composable
private fun PatternEditor(app: InstalledApp, settings: NotificationSettings, relay: NotificationRelay) {
    val saved = settings.patterns[app.packageName].orEmpty()
    var text by rememberSaveable(app.packageName) { mutableStateOf(saved) }
    fun save(value: String) {
        text = value
        val valid = value.isBlank() || VibrationPattern.parse(value) != null
        if (!valid) return
        relay.configure(
            settings.copy(
                patterns = if (value.isBlank()) {
                    settings.patterns - app.packageName
                } else {
                    settings.patterns +
                        (app.packageName to value.trim())
                },
            ),
        )
    }
    val presets = listOf(
        "" to R.string.pattern_pulses,
        "long" to R.string.pattern_long,
        "short_long" to R.string.pattern_short_long,
        "heartbeat" to R.string.pattern_heartbeat,
        "rising" to R.string.pattern_rising,
        "sos" to R.string.pattern_sos,
    )
    io.github.jonassjoh.kronaby.android.ui.dial.DialChoice(
        stringResource(R.string.pattern_label),
        presets.firstOrNull { it.first == text }?.first ?: "custom",
        presets.map { it.first } + "custom",
        { key ->
            presets.firstOrNull { it.first == key }?.let { stringResource(it.second) }
                ?: stringResource(R.string.pattern_custom)
        },
        true,
        { key -> if (key != "custom") save(key) },
    )
    OutlinedTextField(
        value = text,
        onValueChange = { save(it.take(120)) },
        label = { Text(stringResource(R.string.pattern_custom_hint)) },
        isError = text.isNotBlank() && VibrationPattern.parse(text) == null,
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun TextFilterEditor(app: InstalledApp, settings: NotificationSettings, relay: NotificationRelay) {
    val saved = settings.textFilters[app.packageName] ?: TextFilter()
    var include by rememberSaveable(app.packageName) { mutableStateOf(saved.include.joinToString(", ")) }
    var exclude by rememberSaveable(app.packageName) { mutableStateOf(saved.exclude.joinToString(", ")) }
    fun save() {
        val filter = TextFilter(TextFilter.words(include), TextFilter.words(exclude))
        relay.configure(
            settings.copy(
                textFilters = if (filter.empty) {
                    settings.textFilters - app.packageName
                } else {
                    settings.textFilters + (app.packageName to filter)
                },
            ),
        )
    }
    OutlinedTextField(
        value = include,
        onValueChange = { include = it.take(MAX_FILTER) },
        label = { Text(stringResource(R.string.notification_filter_include)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().onFocusChanged { if (!it.isFocused) save() },
    )
    OutlinedTextField(
        value = exclude,
        onValueChange = { exclude = it.take(MAX_FILTER) },
        label = { Text(stringResource(R.string.notification_filter_exclude)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().onFocusChanged { if (!it.isFocused) save() },
    )
    if (include != saved.include.joinToString(", ") || exclude != saved.exclude.joinToString(", ")) {
        CompanionRow(stringResource(R.string.notification_filter_save), onClick = ::save)
    }
}

private const val MAX_FILTER = 300

/** "●●● · 2 people · text filter" — pulses as dots plus what else is set for this app. */
@Composable
private fun appSummary(app: InstalledApp, settings: NotificationSettings, pulses: Int): String {
    val pattern = settings.patterns[app.packageName]
    val parts = mutableListOf(if (pattern.isNullOrBlank()) "●".repeat(pulses) else "∿ $pattern")
    val people = settings.people[app.packageName].orEmpty().size.takeIf { app.packageName !in settings.handsOff } ?: 0
    if (people > 0) parts += pluralStringResource(R.plurals.notification_summary_people, people, people)
    if (settings.textFilters[app.packageName]?.empty ==
        false
    ) {
        parts += stringResource(R.string.notification_summary_filter)
    }
    return parts.joinToString(" · ")
}

/** A small watch face showing where the hour (short) and minute (long) hand will point; empty when unused. */
@Composable
private fun HandsPreview(target: HandTarget?) {
    val ink = MaterialTheme.colorScheme.onSurface
    val faint = MaterialTheme.colorScheme.outlineVariant
    Canvas(Modifier.padding(end = 8.dp).size(32.dp)) {
        val center = Offset(size.width / 2, size.height / 2)
        val radius = size.minDimension / 2 - 1.dp.toPx()
        drawCircle(faint, radius, center, style = Stroke(1.dp.toPx()))
        for (mark in 0 until 12) {
            val angle = Math.toRadians(mark * 30.0 - 90)
            val outer = Offset(
                center.x + radius * kotlin.math.cos(angle).toFloat(),
                center.y + radius * kotlin.math.sin(angle).toFloat(),
            )
            val inner = Offset(
                center.x + radius * 0.82f * kotlin.math.cos(angle).toFloat(),
                center.y + radius * 0.82f * kotlin.math.sin(angle).toFloat(),
            )
            drawLine(faint, inner, outer, 1.dp.toPx())
        }
        fun hand(number: Int, length: Float, width: Float) {
            val angle = Math.toRadians(number % 12 * 30.0 - 90)
            val end = Offset(
                center.x + radius * length * kotlin.math.cos(angle).toFloat(),
                center.y + radius * length * kotlin.math.sin(angle).toFloat(),
            )
            drawLine(ink, center, end, width, cap = StrokeCap.Round)
        }
        target?.hour?.let { hand(it, 0.5f, 2.dp.toPx()) }
        target?.minute?.let { hand(it, 0.78f, 1.4.dp.toPx()) }
    }
}

@Composable
private fun AppIcon(app: InstalledApp) {
    Image(remember(app.icon) { app.icon.asImageBitmap() }, contentDescription = null, modifier = Modifier.size(28.dp))
}

@Composable
private fun SymbolButton(label: String, symbol: CompanionSymbol, onClick: () -> Unit) {
    IconButton(
        onClick = onClick,
        modifier = Modifier.semantics {
            contentDescription = label
        },
    ) { CompanionIcon(symbol) }
}

private object NotificationScroll {
    var index = 0
    var offset = 0
}
