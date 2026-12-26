package io.github.jonassjoh.kronaby.android.modules.automation

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.github.jonassjoh.kronaby.android.R
import io.github.jonassjoh.kronaby.android.automation.AutomationContract
import io.github.jonassjoh.kronaby.android.modules.ModuleEditor
import io.github.jonassjoh.kronaby.android.modules.ModuleEnvironment
import io.github.jonassjoh.kronaby.android.modules.WatchModule
import io.github.jonassjoh.kronaby.android.notifications.InstalledApp
import io.github.jonassjoh.kronaby.android.notifications.InstalledAppRepository
import io.github.jonassjoh.kronaby.android.persistence.WatchActionStore
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionIcon
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionRow
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionSymbol
import io.github.jonassjoh.kronaby.core.actions.ActionAssignment
import io.github.jonassjoh.kronaby.core.actions.IntentBroadcastFeature
import io.github.jonassjoh.kronaby.core.actions.WatchAction
import io.github.jonassjoh.kronaby.core.actions.WatchFeature
import io.github.jonassjoh.kronaby.core.connection.WatchSession
import io.github.jonassjoh.kronaby.core.protocol.WatchButtonEvent
import kotlinx.coroutines.CancellationException

/**
 * Sends the button press as a broadcast for Tasker & co. It carries only the button, gesture and module copy number.
 * Without a chosen receiver any app may see it, and any app can send the same one; see [ButtonReceiver].
 */
class IntentBroadcastModule(
    private val context: Context,
    private val environment: ModuleEnvironment,
    override val action: WatchAction = WatchAction.INTENT_BROADCAST,
) : WatchModule {
    override val title = R.string.action_intent_broadcast
    override val description = R.string.action_intent_broadcast_description
    private var broadcastFeature: IntentBroadcastFeature? = null
    override val feature: WatchFeature? get() = broadcastFeature
    private var receiver by mutableStateOf(ButtonReceiver())

    override fun load(store: WatchActionStore?) {
        receiver = ButtonReceiver.load(store)
    }

    override fun bind(session: WatchSession) {
        broadcastFeature = IntentBroadcastFeature(session, action)
    }

    override fun onEvent(event: WatchButtonEvent, assignment: ActionAssignment?) {
        if (environment.disconnecting()) return
        val target = broadcastFeature ?: return
        environment.execute(action) {
            target.onEvent(event, assignment) {
                val button = event.button ?: return@onEvent
                val gesture = event.gesture ?: return@onEvent
                val broadcast = Intent(AutomationContract.EVENT_BUTTON)
                    .putExtra(AutomationContract.EXTRA_BUTTON, button.name.lowercase())
                    .putExtra(AutomationContract.EXTRA_GESTURE, gesture.name.lowercase())
                    .putExtra(AutomationContract.EXTRA_COPY, action.number)
                receiver.packageName?.let {
                    broadcast.setPackage(it).putExtra(AutomationContract.EXTRA_KEY, receiver.key)
                }
                context.sendBroadcast(broadcast)
            }
        }
    }

    @Composable
    override fun rememberEditor(): ModuleEditor {
        var app by rememberSaveable { mutableStateOf(receiver.app) }
        var key by rememberSaveable { mutableStateOf(receiver.key) }
        val draft = ButtonReceiver(app, key)
        return object : ModuleEditor {
            override val dirty = draft != receiver
            override val configuration = draft.configuration

            override fun saved() {
                receiver = draft
            }

            @Composable
            override fun Settings(editable: Boolean) {
                ReceiverChoice(draft.app, editable) { chosen ->
                    val changed = draft.choose(chosen, receiver)
                    app = changed.app
                    key = changed.key
                }
                if (draft.packageName != null) KeyRows(draft.key)
            }

            @Composable
            override fun Guide() {
                CompanionRow(
                    stringResource(R.string.intent_broadcast_guide_title),
                    subtitle = stringResource(R.string.intent_broadcast_guide, AutomationContract.EVENT_BUTTON),
                )
            }
        }
    }

    @Composable
    private fun KeyRows(key: String) {
        val label = stringResource(R.string.intent_key)
        CompanionRow(label, subtitle = key)
        CompanionRow(stringResource(R.string.intent_key_copy), onClick = {
            context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(label, key))
            Toast.makeText(context, R.string.copied, Toast.LENGTH_SHORT).show()
        })
        Text(stringResource(R.string.intent_key_guide))
    }
}

/** The app that gets the presses, picked from the launcher apps; "" stands for every app. */
@Composable
private fun ReceiverChoice(selected: String, editable: Boolean, onSelect: (String) -> Unit) {
    val context = LocalContext.current
    val repository = remember(context) { InstalledAppRepository(context) }
    var apps by remember { mutableStateOf(repository.cached.orEmpty()) }
    var open by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(repository) {
        try {
            apps = repository.load()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The list stays as it was; the chosen app is shown by its package name.
        }
    }
    val choose = { app: String ->
        onSelect(app)
        open = false
        query = ""
    }
    CompanionRow(
        stringResource(R.string.intent_receiver),
        subtitle = if (selected.isEmpty()) {
            stringResource(R.string.intent_receiver_all)
        } else {
            apps.firstOrNull { it.packageName == selected }?.label ?: selected
        },
        enabled = editable,
        onClick = { open = !open },
        trailing = { CompanionIcon(CompanionSymbol.CHEVRON_DOWN) },
    )
    if (!open || !editable) return
    CompanionRow(stringResource(R.string.intent_receiver_all), onClick = { choose("") })
    OutlinedTextField(
        value = query,
        onValueChange = { query = it.take(MAX_QUERY_LENGTH) },
        label = { Text(stringResource(R.string.notification_search)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    matchingApps(apps, query).forEach { app ->
        CompanionRow(app.label, subtitle = app.packageName, onClick = { choose(app.packageName) })
    }
}

private fun matchingApps(apps: List<InstalledApp>, query: String): List<InstalledApp> = apps.filter {
    it.label.contains(query.trim(), ignoreCase = true) || it.packageName.contains(query.trim(), ignoreCase = true)
}.take(MAX_SHOWN_APPS)

private const val MAX_QUERY_LENGTH = 60
private const val MAX_SHOWN_APPS = 20
