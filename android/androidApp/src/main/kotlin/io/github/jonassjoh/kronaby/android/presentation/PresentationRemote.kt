package io.github.jonassjoh.kronaby.android.presentation

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import androidx.core.content.ContextCompat
import io.github.jonassjoh.kronaby.android.R
import io.github.jonassjoh.kronaby.android.permissions.BluetoothPermissions
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class PresentationState(
    val supported: Boolean = false,
    val registered: Boolean = false,
    val host: String? = null,
    val connected: Boolean = false,
    // Why the keyboard did not start, as a string resource the settings page shows once.
    val message: Int? = null,
)

/**
 * Experimental: the phone acts as a Bluetooth keyboard (HID device profile, Android 9+) for a laptop, and
 * watch buttons send arrow keys for the next or previous slide. Not every phone supports the HID device role.
 */
// HID APIs are only touched after start() checked for Android 9+ and the Bluetooth connect permission.
@SuppressLint("MissingPermission")
@android.annotation.TargetApi(28)
class PresentationRemote(private val context: Context, private val log: (String) -> Unit) {
    private val adapter get() = context.getSystemService(BluetoothManager::class.java)?.adapter
    private var hid: BluetoothHidDevice? = null
    private var host: BluetoothDevice? = null
    private val mutableState = MutableStateFlow(PresentationState(supported = Build.VERSION.SDK_INT >= 28))
    val state = mutableState.asStateFlow()

    private val callback by lazy { createCallback() }

    private fun createCallback() = object : BluetoothHidDevice.Callback() {
        override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
            mutableState.value = state.value.copy(registered = registered)
            log("Presentation keyboard ${if (registered) "registered" else "unregistered"}")
        }

        override fun onConnectionStateChanged(device: BluetoothDevice, state: Int) {
            val connected = state == BluetoothProfile.STATE_CONNECTED
            if (connected) host = device
            mutableState.value = this@PresentationRemote.state.value.copy(
                connected = connected,
                host = runCatching { device.name }.getOrNull() ?: device.address,
            )
            log("Presentation host ${if (connected) "connected" else "state $state"}")
        }
    }

    fun start() {
        if (Build.VERSION.SDK_INT < 28 || hid != null) return
        // Registering the keyboard throws without the permission.
        if (!BluetoothPermissions.canConnect(context)) return failed(R.string.permissions_denied)
        val bluetooth = adapter ?: return failed(R.string.presentation_start_failed)
        val requested = bluetooth.getProfileProxy(
            context,
            object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                    val device = proxy as BluetoothHidDevice
                    hid = device
                    val sdp = BluetoothHidDeviceAppSdpSettings(
                        "Kronaby presenter",
                        "Slide remote",
                        "Kronaby Unofficial",
                        BluetoothHidDevice.SUBCLASS1_KEYBOARD,
                        KEYBOARD_DESCRIPTOR,
                    )
                    val registered = runCatching {
                        device.registerApp(sdp, null, null, ContextCompat.getMainExecutor(context), callback)
                    }.getOrDefault(false)
                    if (!registered) {
                        // A proxy that stays behind would make every later start() return at once.
                        hid = null
                        runCatching { bluetooth.closeProfileProxy(BluetoothProfile.HID_DEVICE, device) }
                        failed(R.string.presentation_start_failed)
                    }
                }

                override fun onServiceDisconnected(profile: Int) {
                    hid = null
                    mutableState.value = state.value.copy(registered = false, connected = false)
                }
            },
            BluetoothProfile.HID_DEVICE,
        )
        if (!requested) failed(R.string.presentation_start_failed)
    }

    private fun failed(message: Int) {
        mutableState.value = state.value.copy(message = message)
        log("Presentation keyboard not started")
    }

    fun clearMessage() {
        mutableState.value = state.value.copy(message = null)
    }

    fun stop() {
        val device = hid ?: return
        runCatching { host?.let(device::disconnect) }
        runCatching { device.unregisterApp() }
        adapter?.closeProfileProxy(BluetoothProfile.HID_DEVICE, device)
        hid = null
        mutableState.value = state.value.copy(registered = false, connected = false)
    }

    fun pairedHosts(): List<BluetoothDevice> = runCatching {
        adapter?.bondedDevices?.toList().orEmpty()
    }.getOrDefault(emptyList())

    fun connect(device: BluetoothDevice): Boolean = hid?.connect(device) == true

    /** Next slide (arrow right) or previous slide (arrow left): key down, then key up. */
    fun slide(next: Boolean): Boolean {
        val device = hid ?: return false
        val target = host ?: return false
        if (!state.value.connected) return false
        val key = if (next) KEY_RIGHT else KEY_LEFT
        val down = device.sendReport(target, 0, byteArrayOf(0, 0, key, 0, 0, 0, 0, 0))
        device.sendReport(target, 0, ByteArray(REPORT_SIZE))
        return down
    }

    companion object {
        @Volatile private var instance: PresentationRemote? = null

        /** One keyboard registration per process, shared by the slide actions and the settings page. */
        fun get(context: Context): PresentationRemote = instance ?: synchronized(this) {
            instance ?: PresentationRemote(context.applicationContext) {}.also { instance = it }
        }

        private const val KEY_RIGHT: Byte = 0x4F
        private const val KEY_LEFT: Byte = 0x50
        private const val REPORT_SIZE = 8

        // Standard boot keyboard: modifiers, reserved byte, six key codes; no report ID.
        private val KEYBOARD_DESCRIPTOR = byteArrayOf(
            0x05, 0x01, 0x09, 0x06, 0xA1.toByte(), 0x01, 0x05, 0x07, 0x19, 0xE0.toByte(), 0x29, 0xE7.toByte(),
            0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95.toByte(), 0x08, 0x81.toByte(), 0x02, 0x95.toByte(), 0x01,
            0x75, 0x08, 0x81.toByte(), 0x01, 0x95.toByte(), 0x06, 0x75, 0x08, 0x15, 0x00, 0x25, 0x65, 0x05, 0x07,
            0x19, 0x00, 0x29, 0x65, 0x81.toByte(), 0x00, 0xC0.toByte(),
        )
    }
}
