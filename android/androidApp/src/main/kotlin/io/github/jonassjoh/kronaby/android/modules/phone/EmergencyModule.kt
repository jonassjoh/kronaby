package io.github.jonassjoh.kronaby.android.modules.phone

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.ContactsContract
import android.telecom.TelecomManager
import android.telephony.PhoneNumberUtils
import android.telephony.SmsManager
import android.telephony.TelephonyManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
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
import io.github.jonassjoh.kronaby.core.actions.SavedPlace
import io.github.jonassjoh.kronaby.core.actions.WatchAction
import io.github.jonassjoh.kronaby.core.actions.WatchFeature
import io.github.jonassjoh.kronaby.core.connection.WatchCommandClient
import io.github.jonassjoh.kronaby.core.connection.WatchSession
import io.github.jonassjoh.kronaby.core.protocol.WatchButtonEvent
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

enum class EmergencyMode { SMS, CALL }

/** The phone's position for the emergency SMS. [ageMillis] is null for a fix taken for this message. */
internal data class EmergencyPosition(
    val latitude: Double,
    val longitude: Double,
    val fixedAt: Long,
    val ageMillis: Long? = null,
) {
    override fun toString(): String = "EmergencyPosition(redacted)"
}

/**
 * The emergency SMS. A cached position that is no longer recent is marked with [lastKnown] (given the time of its
 * fix) and a missing one with [unknown], so an old or absent position never reads as where the phone is now.
 */
internal fun emergencySmsText(
    message: String,
    position: EmergencyPosition?,
    lastKnown: (Long) -> String,
    unknown: String,
): String {
    if (position == null) return "$message $unknown"
    val link = "https://maps.google.com/?q=%.6f,%.6f".format(Locale.ROOT, position.latitude, position.longitude)
    val current = position.ageMillis == null || SavedPlace.recent(position.ageMillis)
    return if (current) "$message $link" else "$message ${lastKnown(position.fixedAt)} $link"
}

private const val CONFIRM_PULSES = 3
private const val CONFIRM_WAIT_MILLIS = 10_000L
private const val CONFIRM_POLL_MILLIS = 250L

/**
 * The pulses that say the SMS or call went out. They wait for a [busy] watch, for example one that pulses for a
 * notification, but not for longer than 10 s: without them the wearer would think it failed and press again.
 */
internal suspend fun confirmEmergency(watch: WatchCommandClient, busy: () -> Boolean, connected: () -> Boolean) {
    withTimeoutOrNull(CONFIRM_WAIT_MILLIS) {
        while (connected() && busy()) delay(CONFIRM_POLL_MILLIS)
    }
    sendWatchFeedback(watch, CONFIRM_PULSES, eligible = connected, failed = {})
}

/**
 * Emergency gesture. SMS sends the configured text plus a map link to the phone's position; Call dials the
 * number directly. The watch pulses three times when the SMS or the call was handed to Android, but never for an
 * emergency number: Android only lets the phone app call those and opens that app with the number instead.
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
        val call = mode == EmergencyMode.CALL
        val callBlocked = call && emergencyNumber(number)
        environment.scope.launch {
            val ok = runCatching { if (call) placeCall() else sendSms() }.getOrElse { false }
            when {
                !ok -> environment.report(context.getString(R.string.emergency_failed))

                // No call was placed, so the watch must not confirm one.
                callBlocked -> environment.report(context.getString(R.string.emergency_call_blocked))

                else -> confirm(session)
            }
        }
    }

    /** Whether Android treats [candidate] as an emergency number, which only the phone app may call. */
    private fun emergencyNumber(candidate: String): Boolean = runCatching {
        val dialled = PhoneNumberUtils.stripSeparators(candidate)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            context.getSystemService(TelephonyManager::class.java).isEmergencyNumber(dialled)
        } else {
            @Suppress("DEPRECATION")
            PhoneNumberUtils.isEmergencyNumber(dialled)
        }
    }.getOrDefault(false)

    private suspend fun confirm(session: WatchSession) =
        confirmEmergency(session, environment.busy) { target === session && !environment.disconnecting() }

    private suspend fun sendSms(): Boolean {
        if (!granted(Manifest.permission.SEND_SMS)) return false
        val text = emergencySmsText(
            message.ifBlank { context.getString(R.string.emergency_default_message) },
            position(),
            { fixedAt ->
                val time = Instant.ofEpochMilli(fixedAt).atZone(ZoneId.systemDefault())
                context.getString(
                    R.string.emergency_position_old,
                    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT).format(time),
                )
            },
            context.getString(R.string.emergency_position_unknown),
        )
        val sms = if (Build.VERSION.SDK_INT >= 31) {
            context.getSystemService(SmsManager::class.java)
        } else {
            @Suppress("DEPRECATION")
            SmsManager.getDefault()
        }
        sms.sendMultipartTextMessage(number, null, sms.divideMessage(text), null, null)
        return true
    }

    /** A fix taken now, else the newest cached one with its age: after hours indoors that can be far off. */
    private suspend fun position(): EmergencyPosition? {
        if (!location.permitted()) return null
        val fresh = withTimeoutOrNull(LOCATION_TIMEOUT_MILLIS) { runCatching { location.fetch() }.getOrNull() }
        if (fresh != null) return EmergencyPosition(fresh.latitude, fresh.longitude, fresh.capturedAt)
        val cached = location.newestCached() ?: return null
        val ageMillis = (SystemClock.elapsedRealtimeNanos() - cached.elapsedRealtimeNanos) / NANOS_PER_MILLI
        return EmergencyPosition(cached.latitude, cached.longitude, cached.time, ageMillis)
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
        var located by remember { mutableStateOf(location.permitted()) }
        var background by remember { mutableStateOf(location.backgroundPermitted()) }
        val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            located = location.permitted()
        }
        val backgroundPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
            background = location.backgroundPermitted()
        }
        LifecycleResumeEffect(Unit) {
            located = location.permitted()
            background = location.backgroundPermitted()
            onPauseOrDispose { }
        }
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
                if (mode == EmergencyMode.CALL && emergencyNumber(number)) {
                    environment.report(context.getString(R.string.emergency_call_blocked))
                }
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
                    try {
                        contact.launch(
                            android.content.Intent(android.content.Intent.ACTION_PICK)
                                .setType(ContactsContract.CommonDataKinds.Phone.CONTENT_TYPE),
                        )
                    } catch (_: ActivityNotFoundException) {
                        environment.report(context.getString(R.string.emergency_contacts_unavailable))
                    }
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
                if (modeDraft == EmergencyMode.CALL) Text(stringResource(R.string.emergency_call_blocked))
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
                // Without "all the time" Android gives a closed app no position, and the SMS can only say so.
                if (modeDraft == EmergencyMode.SMS && located && !background && Build.VERSION.SDK_INT >= 29) {
                    CompanionRow(
                        stringResource(R.string.emergency_background),
                        subtitle = stringResource(R.string.lost_watch_background_description),
                        onClick = { backgroundPermission.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION) },
                    )
                }
                Text(stringResource(R.string.emergency_guide))
            }
        }
    }

    private companion object {
        const val NUMBER = "emergency.number"
        const val MODE = "emergency.mode"
        const val MESSAGE = "emergency.message"
        const val LOCATION_TIMEOUT_MILLIS = 10_000L
        const val NANOS_PER_MILLI = 1_000_000L
    }
}
