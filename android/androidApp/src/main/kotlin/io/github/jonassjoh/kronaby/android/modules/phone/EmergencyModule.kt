package io.github.jonassjoh.kronaby.android.modules.phone

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.ContactsContract
import android.telecom.TelecomManager
import android.telephony.SmsManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import io.github.jonassjoh.kronaby.android.R
import io.github.jonassjoh.kronaby.android.modules.ModuleEditor
import io.github.jonassjoh.kronaby.android.modules.ModuleEnvironment
import io.github.jonassjoh.kronaby.android.modules.WatchModule
import io.github.jonassjoh.kronaby.android.modules.feedback.sendWatchFeedback
import io.github.jonassjoh.kronaby.android.modules.location.AndroidBookmarkLocation
import io.github.jonassjoh.kronaby.android.persistence.ModuleConfiguration
import io.github.jonassjoh.kronaby.android.persistence.WatchActionStore
import io.github.jonassjoh.kronaby.android.ui.designsystem.CompanionRow
import io.github.jonassjoh.kronaby.android.ui.dial.DialChoice
import io.github.jonassjoh.kronaby.core.actions.ActionAssignment
import io.github.jonassjoh.kronaby.core.actions.ButtonActionFeature
import io.github.jonassjoh.kronaby.core.actions.WatchAction
import io.github.jonassjoh.kronaby.core.actions.WatchFeature
import io.github.jonassjoh.kronaby.core.connection.WatchSession
import io.github.jonassjoh.kronaby.core.protocol.WatchButtonEvent
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

enum class EmergencyMode { SMS, CALL }

/**
 * Emergency gesture. SMS sends the configured text plus a map link to the phone's position; Call dials the
 * number directly. The watch pulses three times when the SMS was handed to Android or the call was placed.
 */
class EmergencyModule(
    private val context: Context,
    private val environment: ModuleEnvironment,
    override val action: WatchAction = WatchAction.EMERGENCY,
) : WatchModule {
    override val title = R.string.action_emergency
    override val description = R.string.action_emergency_description
    private var trigger: ButtonActionFeature? = null
    override val feature: WatchFeature? get() = trigger
    private var target: WatchSession? = null
    private var number by mutableStateOf("")
    private var mode by mutableStateOf(EmergencyMode.SMS)
    private var message by mutableStateOf("")
    private val location = AndroidBookmarkLocation(context)

    override fun load(store: WatchActionStore?) {
        number = store?.string(NUMBER).orEmpty()
        mode = store?.string(MODE)?.let { name -> EmergencyMode.entries.firstOrNull { it.name == name } }
            ?: EmergencyMode.SMS
        message = store?.string(MESSAGE).orEmpty()
    }

    override fun bind(session: WatchSession) {
        target = session
        trigger = ButtonActionFeature(session, action)
    }

    private fun granted(permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    override fun onEvent(event: WatchButtonEvent, assignment: ActionAssignment?) {
        if (environment.disconnecting() || trigger?.requested(event, assignment) != true) return
        val session = target ?: return
        if (number.isBlank()) {
            environment.report(context.getString(R.string.emergency_no_number))
            return
        }
        // Not through environment.execute: the SMS or call only uses the phone, so a watch busy with a notification
        // must not swallow the press. Pushers, Test now and macros check that the action is enabled.
        environment.scope.launch {
            val ok = runCatching {
                when (mode) {
                    EmergencyMode.SMS -> sendSms()
                    EmergencyMode.CALL -> placeCall()
                }
            }.getOrElse { false }
            if (ok) confirm(session) else environment.report(context.getString(R.string.emergency_failed))
        }
    }

    /** The pulses are a watch write: they wait for a watch that is busy, for example with a notification's hands. */
    private suspend fun confirm(session: WatchSession) {
        withTimeoutOrNull(CONFIRM_WAIT_MILLIS) {
            while (target === session && !watchFree()) delay(CONFIRM_POLL_MILLIS)
        }
        sendWatchFeedback(session, CONFIRM_PULSES, eligible = { target === session && watchFree() }, failed = {})
    }

    private fun watchFree(): Boolean {
        var free = false
        if (!environment.disconnecting()) environment.execute(action) { free = true }
        return free
    }

    private suspend fun sendSms(): Boolean {
        if (!granted(Manifest.permission.SEND_SMS)) return false
        val place = if (location.permitted()) {
            withTimeoutOrNull(LOCATION_TIMEOUT_MILLIS) { runCatching { location.fetch() }.getOrNull() }
                ?.let { it.latitude to it.longitude } ?: location.lastKnown()
        } else {
            null
        }
        val text = buildString {
            append(message.ifBlank { context.getString(R.string.emergency_default_message) })
            place?.let { (lat, lon) ->
                append(" https://maps.google.com/?q=%.6f,%.6f".format(java.util.Locale.ROOT, lat, lon))
            }
        }
        val sms = if (Build.VERSION.SDK_INT >= 31) {
            context.getSystemService(SmsManager::class.java)
        } else {
            @Suppress("DEPRECATION")
            SmsManager.getDefault()
        }
        sms.sendMultipartTextMessage(number, null, sms.divideMessage(text), null, null)
        return true
    }

    @android.annotation.SuppressLint("MissingPermission") // CALL_PHONE is checked on the first line.
    private fun placeCall(): Boolean {
        if (!granted(Manifest.permission.CALL_PHONE)) return false
        // TelecomManager places the call without an activity start, so it also works with the app in the background.
        context.getSystemService(TelecomManager::class.java).placeCall(Uri.fromParts("tel", number, null), null)
        return true
    }

    @Composable
    override fun rememberEditor(): ModuleEditor {
        var numberDraft by rememberSaveable { mutableStateOf(number) }
        var modeDraft by rememberSaveable { mutableStateOf(mode) }
        var messageDraft by rememberSaveable { mutableStateOf(message) }
        val contact = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val uri = result.data?.data ?: return@rememberLauncherForActivityResult
            runCatching {
                context.contentResolver.query(
                    uri,
                    arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER),
                    null,
                    null,
                    null,
                )?.use { cursor -> if (cursor.moveToFirst()) numberDraft = cursor.getString(0).orEmpty() }
            }
        }
        val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }
        return object : ModuleEditor {
            override val dirty = numberDraft != number || modeDraft != mode || messageDraft != message
            override val valid = numberDraft.isNotBlank()
            override val validationError = R.string.emergency_no_number
            override val configuration = ModuleConfiguration {
                it.string(NUMBER, numberDraft.trim())
                it.string(MODE, modeDraft.name)
                it.string(MESSAGE, messageDraft)
            }

            override fun saved() {
                number = numberDraft.trim()
                mode = modeDraft
                message = messageDraft
            }

            @Composable
            override fun Settings(editable: Boolean) {
                OutlinedTextField(
                    value = numberDraft,
                    onValueChange = { numberDraft = it.take(40) },
                    label = { Text(stringResource(R.string.emergency_number)) },
                    singleLine = true,
                    enabled = editable,
                    modifier = Modifier.fillMaxWidth(),
                )
                CompanionRow(stringResource(R.string.emergency_pick_contact), enabled = editable, onClick = {
                    contact.launch(
                        android.content.Intent(android.content.Intent.ACTION_PICK)
                            .setType(ContactsContract.CommonDataKinds.Phone.CONTENT_TYPE),
                    )
                })
                DialChoice(
                    stringResource(R.string.emergency_mode),
                    modeDraft,
                    EmergencyMode.entries,
                    {
                        stringResource(
                            if (it == EmergencyMode.SMS) R.string.emergency_mode_sms else R.string.emergency_mode_call,
                        )
                    },
                    editable,
                    { modeDraft = it },
                )
                if (modeDraft == EmergencyMode.SMS) {
                    OutlinedTextField(
                        value = messageDraft,
                        onValueChange = { messageDraft = it.take(300) },
                        label = { Text(stringResource(R.string.emergency_message)) },
                        placeholder = { Text(stringResource(R.string.emergency_default_message)) },
                        enabled = editable,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                CompanionRow(stringResource(R.string.emergency_allow), onClick = {
                    permissions.launch(
                        if (modeDraft == EmergencyMode.SMS) {
                            arrayOf(
                                Manifest.permission.SEND_SMS,
                                Manifest.permission.ACCESS_COARSE_LOCATION,
                                Manifest.permission.ACCESS_FINE_LOCATION,
                            )
                        } else {
                            arrayOf(Manifest.permission.CALL_PHONE)
                        },
                    )
                })
                Text(stringResource(R.string.emergency_guide))
            }
        }
    }

    private companion object {
        const val NUMBER = "emergency.number"
        const val MODE = "emergency.mode"
        const val MESSAGE = "emergency.message"
        const val CONFIRM_PULSES = 3
        const val CONFIRM_WAIT_MILLIS = 10_000L
        const val CONFIRM_POLL_MILLIS = 250L
        const val LOCATION_TIMEOUT_MILLIS = 10_000L
    }
}
