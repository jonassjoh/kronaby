package io.github.jonassjoh.kronaby.android

import android.annotation.TargetApi
import android.companion.AssociationInfo
import android.companion.CompanionDeviceManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.content.IntentSender
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import io.github.jonassjoh.kronaby.android.app.KronabyApplication
import io.github.jonassjoh.kronaby.android.app.WatchRuntime
import io.github.jonassjoh.kronaby.android.diagnostics.DiagnosticLog
import io.github.jonassjoh.kronaby.android.diagnostics.writeSharedLog
import io.github.jonassjoh.kronaby.android.permissions.BluetoothPermissions
import io.github.jonassjoh.kronaby.android.ui.KronabyScreen
import io.github.jonassjoh.kronaby.core.connection.SessionState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.Instant

class MainActivity : ComponentActivity() {
    // Every watch slot follows the app's foreground state, not only the one on screen.
    private val allRuntimes get() = (application as KronabyApplication).runtimes
    private lateinit var model: WatchRuntime
    private val companionConsent = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        if (it.resultCode == RESULT_OK) {
            model.completeBackgroundSetup()
        } else {
            model.backgroundSetupFailed("Android's dialog was closed without approval (result ${it.resultCode})")
        }
    }
    private val backgroundPermissionRequest =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (BluetoothPermissions.canConnect(this)) requestBackgroundSetup() else model.permissionDenied()
        }
    private val saveDiagnosticsRequest =
        registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) {
            if (it == null) model.cancelDiagnosticExport() else model.saveDiagnostics(it)
        }
    private val scanPermissionRequest =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (BluetoothPermissions.canScan(this)) model.scan() else model.permissionDenied()
        }
    private val knownDevicePermissionRequest =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (BluetoothPermissions.canConnect(this)) model.refreshKnownDevices() else model.permissionDenied()
        }
    private val reconnectPermissionRequest =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (BluetoothPermissions.canConnect(this)) model.reconnectRemembered() else model.permissionDenied()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        model = (application as KronabyApplication).watchRuntime
        // A copy made for sharing holds the whole log; it is not kept once the receiving app has had it.
        lifecycleScope.launch(Dispatchers.IO) {
            DiagnosticLog.removeSharedCopies(
                File(cacheDir, SHARED_LOG_DIRECTORY),
                System.currentTimeMillis(),
                SHARED_LOG_KEEP,
            )
        }

        setContent {
            KronabyScreen(
                model = model,
                onBackgroundChange = { enabled ->
                    if (!enabled) {
                        model.setBackgroundEnabled(false)
                    } else if (BluetoothPermissions.canConnect(this)) {
                        requestBackgroundSetup()
                    } else {
                        backgroundPermissionRequest.launch(BluetoothPermissions.connectPermissions())
                    }
                },
                onReconnect = {
                    if (BluetoothPermissions.canConnect(this)) {
                        model.reconnectRemembered()
                    } else {
                        reconnectPermissionRequest.launch(BluetoothPermissions.connectPermissions())
                    }
                },
                onScan = {
                    if (BluetoothPermissions.canScan(this)) {
                        model.scan()
                    } else {
                        scanPermissionRequest.launch(BluetoothPermissions.scanPermissions())
                    }
                },
                onKnownDevices = {
                    if (BluetoothPermissions.canConnect(this)) {
                        model.refreshKnownDevices()
                    } else {
                        knownDevicePermissionRequest.launch(BluetoothPermissions.connectPermissions())
                    }
                },
                onShare = ::shareDiagnostics,
                onSave = {
                    model.prepareDiagnosticExport()
                    try {
                        val timestamp = Instant.now().toString().replace(':', '-')
                        saveDiagnosticsRequest.launch("kronaby-unofficial-$timestamp.log.txt")
                    } catch (error: ActivityNotFoundException) {
                        model.diagnosticExportFailed(error)
                    } catch (error: SecurityException) {
                        model.diagnosticExportFailed(error)
                    }
                },
            )
        }
        offerCompanionAccessOnConnect()
    }

    // A day log is several megabytes; as text inside the intent it exceeds Android's limit and crashes the app.
    private fun shareDiagnostics() {
        lifecycleScope.launch {
            val shared = try {
                withContext(Dispatchers.IO) {
                    val timestamp = Instant.now().toString().replace(':', '-')
                    val file = writeSharedLog(
                        File(cacheDir, SHARED_LOG_DIRECTORY),
                        "kronaby-unofficial-$timestamp.log.txt",
                        model.diagnosticText(),
                    )
                    FileProvider.getUriForFile(this@MainActivity, "$packageName.shared-log", file)
                }
            } catch (error: IOException) {
                model.diagnosticExportFailed(error)
                return@launch
            } catch (error: IllegalArgumentException) {
                model.diagnosticExportFailed(error)
                return@launch
            }
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, shared)
                clipData = ClipData.newRawUri(null, shared)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            try {
                startActivity(Intent.createChooser(intent, getString(R.string.share_title)))
            } catch (error: ActivityNotFoundException) {
                model.diagnosticExportFailed(error)
            }
        }
    }

    /** Ask for Android's companion consent automatically the first time a watch connects. */
    private fun offerCompanionAccessOnConnect() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                model.state
                    // The watch is saved after the session reports READY, so wait until connecting has finished.
                    .map {
                        it.connection == SessionState.READY && !it.busy && it.hasRememberedWatch &&
                            it.backgroundEnabled && !it.backgroundAssociated
                    }
                    .distinctUntilChanged()
                    .collect { eligible ->
                        if (eligible && model.takeCompanionOffer()) requestBackgroundSetup()
                    }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (Build.VERSION.SDK_INT < 29) allRuntimes.forEach { it.onForeground() }
    }

    // Only leaving the app counts as background. System dialogs (permissions, companion consent) pause the
    // activity but keep it visible, and must not drop the watch connection.
    override fun onStop() {
        if (!isChangingConfigurations) allRuntimes.forEach { it.stopForBackground() }
        super.onStop()
    }

    @TargetApi(29)
    override fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) {
        super.onTopResumedActivityChanged(isTopResumedActivity)
        if (!::model.isInitialized) return
        if (isTopResumedActivity) allRuntimes.forEach { it.onForeground() }
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    private fun requestBackgroundSetup() {
        if (model.enableBackgroundIfAssociated()) return
        val request = model.backgroundAssociationRequest() ?: return
        val manager =
            getSystemService(CompanionDeviceManager::class.java)
                ?: return model.backgroundSetupFailed("no companion device manager")
        try {
            manager.associate(
                request,
                object : CompanionDeviceManager.Callback() {
                    override fun onDeviceFound(chooserLauncher: IntentSender) {
                        launchConsent(chooserLauncher)
                    }
                    override fun onAssociationPending(intentSender: IntentSender) {
                        launchConsent(intentSender)
                    }

                    @TargetApi(33)
                    override fun onAssociationCreated(associationInfo: AssociationInfo) {
                        model.completeBackgroundSetup()
                    }
                    override fun onFailure(error: CharSequence?) {
                        model.backgroundSetupFailed("Android answered: ${error ?: "nothing"}")
                    }
                },
                Handler(Looper.getMainLooper()),
            )
        } catch (error: Exception) {
            model.backgroundSetupFailed("request rejected: ${error.javaClass.simpleName}")
        }
    }

    private fun launchConsent(sender: IntentSender) {
        try {
            companionConsent.launch(IntentSenderRequest.Builder(sender).build())
        } catch (error: Exception) {
            model.backgroundSetupFailed("dialog not opened: ${error.javaClass.simpleName}")
        }
    }
}

// Must match the path in res/xml/shared_log_paths.xml.
private const val SHARED_LOG_DIRECTORY = "shared-log"
private val SHARED_LOG_KEEP: java.time.Duration = java.time.Duration.ofHours(1)
