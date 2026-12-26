@file:Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")

package io.github.jonassjoh.kronaby.android.bluetooth

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import io.github.jonassjoh.kronaby.android.R
import io.github.jonassjoh.kronaby.core.compatibility.DeviceInformation
import io.github.jonassjoh.kronaby.core.connection.GattStatusException
import io.github.jonassjoh.kronaby.core.connection.WatchTransport
import io.github.jonassjoh.kronaby.core.protocol.WatchProtocol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/** Called on the main dispatcher after runtime permission checks; callbacks use that same looper. */
@SuppressLint("MissingPermission")
class AndroidWatchTransport(
    private val context: Context,
    private val device: BluetoothDevice,
    private val onEvent: (ByteArray) -> Unit,
    private val onDisconnected: (reason: String, status: Int) -> Unit,
    private val log: (String) -> Unit,
    // Someone is waiting for this connection (the app is open), so its setup may use the fast interval.
    private val awaited: () -> Boolean = { false },
    // Bluetooth reported the link lost; called before the pending operation fails and before onDisconnected.
    private val onLinkLost: () -> Unit = {},
) : WatchTransport {
    private var gatt: BluetoothGatt? = null
    private var pending: CompletableDeferred<ByteArray>? = null
    private var pendingKey: String? = null
    private var command: BluetoothGattCharacteristic? = null
    private var negotiatedMtu = DEFAULT_MTU
    override var isConnected = false
        private set
    override var deviceInformation = DeviceInformation()
        private set

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(client: BluetoothGatt, status: Int, newState: Int) {
            if (client !== gatt) return
            log("GATT connection state $newState, status $status")
            if (!isConnected && pendingKey == "connect" &&
                (status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED)
            ) {
                // Still connecting: fail only this attempt, so connect() can retry instead of ending the session.
                closeWithError(context.getString(R.string.transport_disconnected, status))
                return
            }
            if (status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED) {
                val reason = if (status == 5 || status == 15) {
                    context.getString(R.string.transport_auth_failed, status)
                } else {
                    context.getString(R.string.transport_disconnected, status)
                }
                // Failing the pending operation resumes its caller at once, and that caller's error handling ends the
                // session. An owner that counts losses of a ready connection has to look before that.
                onLinkLost()
                closeWithError(reason)
                onDisconnected(reason, status)
            } else if (newState == BluetoothProfile.STATE_CONNECTED) {
                isConnected = true
                complete("connect", status)
            }
        }

        override fun onMtuChanged(client: BluetoothGatt, mtu: Int, status: Int) {
            if (client !== gatt) return
            if (status == BluetoothGatt.GATT_SUCCESS) negotiatedMtu = mtu
            complete("mtu", status)
        }

        override fun onServicesDiscovered(client: BluetoothGatt, status: Int) {
            if (client !== gatt) return
            log("Services discovered: status $status, ${client.services.size} services")
            // What follows is dozens of reads and writes (subscriptions, command map, capabilities, clock, dials).
            // At the watch's own 500 ms interval that takes many seconds. With the app open, ask for the fast interval
            // while it runs; reconnections in the background stay slow, which is easier on the watch battery.
            if (fastResponse(context)) {
                boost(SETUP_BOOST_MILLIS)
                log("Fast response: high connection priority requested")
            } else if (awaited()) {
                boost(SETUP_BOOST_MILLIS)
                log("High connection priority requested for the connection setup")
            }
            complete("services", status)
        }

        override fun onCharacteristicRead(
            client: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
            status: Int,
        ) {
            if (client === gatt) complete("read:${characteristic.uuid}", status, value.copyOf())
        }

        override fun onCharacteristicRead(
            client: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            // Android sets the value only for a successful read, so after a failed first read it can still be null.
            if (Build.VERSION.SDK_INT < 33) {
                onCharacteristicRead(client, characteristic, characteristic.value ?: byteArrayOf(), status)
            }
        }

        override fun onCharacteristicWrite(
            client: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) {
            if (client === gatt) complete("write:${characteristic.uuid}", status)
        }

        override fun onDescriptorWrite(client: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (client === gatt) complete("descriptor:${descriptor.characteristic.uuid}", status)
        }

        override fun onCharacteristicChanged(
            client: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            if (client !== gatt) return
            if (characteristic.uuid == EVENTS_UUID) {
                onEvent(value.copyOf())
            } else {
                log("Command notification: ${value.size} bytes; raw response omitted")
            }
        }

        override fun onCharacteristicChanged(client: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33) onCharacteristicChanged(client, characteristic, characteristic.value)
        }
    }

    private fun complete(key: String, status: Int, value: ByteArray = byteArrayOf()) {
        if (key != pendingKey) return
        if (status == BluetoothGatt.GATT_SUCCESS) {
            pending?.complete(value)
        } else {
            pending?.completeExceptionally(GattStatusException("GATT $key failed (status $status)"))
        }
    }

    private suspend fun operation(
        key: String,
        timeoutMillis: Long = OPERATION_TIMEOUT_MILLIS,
        closeOnTimeout: Boolean = true,
        start: () -> Boolean,
    ): ByteArray {
        check(Looper.myLooper() == Looper.getMainLooper()) { "GATT operations require the main dispatcher" }
        check(pending == null) { "Another GATT operation is in progress" }
        val result = CompletableDeferred<ByteArray>()
        pending = result
        pendingKey = key
        try {
            // Android briefly rejects requests while its GATT client is still busy, e.g. right after another app
            // interrupted a long read. A rejected request was never sent, so trying again is safe.
            var attempt = 1
            while (!start()) {
                check(key != "connect" && attempt < REJECTED_ATTEMPTS) { "Android rejected GATT operation: $key" }
                log("Android busy, retrying $key")
                delay(REJECTED_RETRY_MILLIS * attempt)
                check(gatt != null) { "Disconnected" }
                attempt++
            }
            return withTimeoutOrNull(timeoutMillis) { result.await() } ?: run {
                // A timeout must not surface as a CancellationException: callers would treat it as a silent cancel.
                if (closeOnTimeout) closeWithError("GATT $key timed out")
                throw GattTimeoutException("GATT $key timed out after ${timeoutMillis / 1000} s")
            }
        } catch (error: GattTimeoutException) {
            throw error
        } catch (error: Throwable) {
            // A late callback cannot be allowed to complete a subsequent operation. An error status is the final
            // callback, so the link stays open and the caller may retry.
            if (error !is GattStatusException) closeWithError("GATT operation ended before completion")
            throw error
        } finally {
            pending = null
            pendingKey = null
        }
    }

    override suspend fun connect() {
        check(gatt == null) { "Transport already in use" }
        log("GATT connect: bond state ${device.bondState}, type ${device.type}")
        // Kronaby watches only talk to a paired phone; an unpaired watch fails with status 133 at once.
        if (device.bondState == BluetoothDevice.BOND_NONE) bond()
        var attempt = 1
        while (true) {
            try {
                operation("connect") {
                    gatt =
                        device.connectGatt(
                            context,
                            false,
                            callback,
                            BluetoothDevice.TRANSPORT_LE,
                            BluetoothDevice.PHY_LE_1M_MASK,
                            Handler(Looper.getMainLooper()),
                        )
                    gatt != null
                }
                break
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                // Status 133 is Android's generic GATT error and often clears on a second try.
                if (attempt >= CONNECT_ATTEMPTS) throw error
                log("GATT connect attempt $attempt failed (${error.message}); retrying")
                gatt = null
                delay(CONNECT_RETRY_MILLIS * attempt)
                attempt++
            }
        }
        val client = checkNotNull(gatt)
        requestLargeMtu(client)
        operation("services") { client.discoverServices() }
        val service = client.getService(SERVICE_UUID) ?: run {
            // Service UUIDs are public GATT metadata, not identifiers of the watch or the user.
            log("Kronaby service missing; services: ${client.services.joinToString { it.uuid.toString() }}")
            error(context.getString(R.string.transport_service_missing))
        }
        command = service.getCharacteristic(COMMAND_UUID)
            ?: error(context.getString(R.string.transport_command_missing))
        val characteristic = checkNotNull(command)
        require(characteristic.properties and BluetoothGattCharacteristic.PROPERTY_READ != 0) {
            "Command characteristic does not support reads"
        }
        require(characteristic.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) {
            "This diagnostic version requires writes with response"
        }

        subscribe(characteristic)
        val events = service.getCharacteristic(EVENTS_UUID)
        if (events != null) subscribe(events) else log("Separate event characteristic is unavailable")
        readDeviceInformation(client)
    }

    private val priorityHandler = Handler(Looper.getMainLooper())
    private var boostedUntil = 0L
    private val relaxPriority = Runnable {
        boostedUntil = 0
        if (!fastResponse(context)) {
            runCatching { gatt?.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_LOW_POWER) }
        }
    }

    /**
     * The Apex asks for a 500 ms connection interval, so every write takes about 0.75 s. After a button press
     * ask for the fast interval for a few seconds, then go back to low power.
     */
    override fun boost() = boost(BOOST_MILLIS)

    private fun boost(millis: Long) {
        val client = gatt ?: return
        val now = SystemClock.elapsedRealtime()
        // A shorter request never cuts a longer one short (a button press during the connection setup, or the reverse).
        boostedUntil = maxOf(boostedUntil, now + millis)
        // Asked again every time: the watch may have gone back to its own slow interval in the meantime.
        runCatching { client.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH) }
        priorityHandler.removeCallbacks(relaxPriority)
        priorityHandler.postDelayed(relaxPriority, boostedUntil - now)
    }

    /** True once this transport paired the watch; the session then ends the watch's setup mode. */
    var pairedNow = false
        private set

    /** Starts Android pairing and waits for the user to confirm it. */
    private suspend fun bond() {
        log("Watch is not paired; starting Android pairing")
        val result = CompletableDeferred<Boolean>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val changed = IntentCompat.getParcelableExtra(
                    intent,
                    BluetoothDevice.EXTRA_DEVICE,
                    BluetoothDevice::class.java,
                )
                if (changed?.address != device.address) return
                when (intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE)) {
                    BluetoothDevice.BOND_BONDED -> result.complete(true)
                    BluetoothDevice.BOND_NONE -> result.complete(false)
                }
            }
        }
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED),
            ContextCompat.RECEIVER_EXPORTED,
        )
        try {
            if (!device.createBond() && device.bondState != BluetoothDevice.BOND_BONDING) result.complete(false)
            withTimeoutOrNull(BOND_TIMEOUT_MILLIS) { result.await() }
        } finally {
            runCatching { context.unregisterReceiver(receiver) }
        }
        log("Pairing finished; bond state ${device.bondState}")
        pairedNow = device.bondState == BluetoothDevice.BOND_BONDED
        check(device.bondState == BluetoothDevice.BOND_BONDED) { context.getString(R.string.transport_pairing_failed) }
    }

    /**
     * With the default 23-byte MTU, command-map pages need several partial reads. Another app on the same link
     * (usually the official app) can change the value between them, and Android then fails the read with status 7.
     * A large MTU lets a whole response arrive in one read.
     */
    private suspend fun requestLargeMtu(client: BluetoothGatt) {
        try {
            // Android 14+ may already have negotiated the MTU for the shared link; Android 17 then sends no
            // onMtuChanged at all (seen on a Kronaby Apex). Wait briefly and carry on with the link intact.
            operation("mtu", MTU_TIMEOUT_MILLIS, closeOnTimeout = false) { client.requestMtu(MAX_MTU) }
            log("MTU: $negotiatedMtu")
        } catch (error: GattStatusException) {
            log("Larger MTU unavailable (${error.message}); long responses use several reads")
        } catch (error: GattTimeoutException) {
            log("No MTU reply within ${MTU_TIMEOUT_MILLIS / 1000} s; continuing with the current MTU")
        }
    }

    private suspend fun subscribe(characteristic: BluetoothGattCharacteristic) {
        val notify = characteristic.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0
        val indicate = characteristic.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0
        if (!notify && !indicate) return
        val client = checkNotNull(gatt)
        val descriptor = characteristic.getDescriptor(UUID.fromString("00002902-0000-1000-8000-00805f9b34fb"))
            ?: error("Notification descriptor is missing")
        check(client.setCharacteristicNotification(characteristic, true)) { "Could not enable notifications" }
        val value = if (notify) {
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        } else {
            BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        }

        operation("descriptor:${characteristic.uuid}") {
            if (Build.VERSION.SDK_INT >= 33) {
                client.writeDescriptor(descriptor, value) == BluetoothStatusCodes.SUCCESS
            } else {
                descriptor.value = value
                client.writeDescriptor(descriptor)
            }
        }
    }

    private suspend fun readDeviceInformation(client: BluetoothGatt) {
        val service = client.getService(UUID.fromString("0000180a-0000-1000-8000-00805f9b34fb")) ?: return
        for ((field, shortId) in listOf("Model" to "2a24", "Firmware" to "2a26")) {
            val characteristic = service.getCharacteristic(UUID.fromString("0000$shortId-0000-1000-8000-00805f9b34fb"))
                ?: continue
            // Do not read serial-number or manufacturer-specific identifier fields.
            val value = operation("read:${characteristic.uuid}") { client.readCharacteristic(characteristic) }
            // Cache keys must preserve the reported version, not a normalized/truncated approximation.
            val text = value.decodeToString().trimEnd('\u0000').takeIf {
                it.isNotBlank() && it.length <= DEVICE_INFORMATION_TEXT_LIMIT &&
                    it.none { character -> character.isISOControl() || character == '\uFFFD' }
            }
            deviceInformation = if (shortId == "2a24") {
                deviceInformation.copy(model = text)
            } else {
                deviceInformation.copy(firmware = text)
            }
            log("$field: ${text ?: "Unavailable"}")
        }
    }

    override suspend fun readCommand(): ByteArray {
        val client = checkNotNull(gatt) { "Disconnected" }
        val characteristic = checkNotNull(command)
        return operation("read:${characteristic.uuid}") { client.readCharacteristic(characteristic) }
    }

    override suspend fun writeCommand(bytes: ByteArray) {
        val client = checkNotNull(gatt) { "Disconnected" }
        val characteristic = checkNotNull(command)
        operation("write:${characteristic.uuid}") {
            if (Build.VERSION.SDK_INT >= 33) {
                client.writeCharacteristic(
                    characteristic,
                    bytes,
                    BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT,
                ) == BluetoothStatusCodes.SUCCESS
            } else {
                characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                characteristic.value = bytes
                client.writeCharacteristic(characteristic)
            }
        }
    }

    private fun closeWithError(reason: String) {
        val client = gatt
        gatt = null
        command = null
        isConnected = false
        priorityHandler.removeCallbacks(relaxPriority)
        boostedUntil = 0
        deviceInformation = DeviceInformation()
        pending?.completeExceptionally(IllegalStateException(reason))
        runCatching { client?.disconnect() }
        runCatching { client?.close() }
    }

    override fun close() = closeWithError("Disconnected by user or session cleanup")

    internal companion object {
        const val DEVICE_INFORMATION_TEXT_LIMIT = 80
        const val DEFAULT_MTU = 23
        const val REJECTED_ATTEMPTS = 5
        const val REJECTED_RETRY_MILLIS = 200L

        // Largest MTU Android accepts; a full 512-byte attribute value fits in one read.
        const val MAX_MTU = 517
        const val OPERATION_TIMEOUT_MILLIS = 30_000L
        const val MTU_TIMEOUT_MILLIS = 5_000L
        const val CONNECT_ATTEMPTS = 3
        const val BOOST_MILLIS = 60_000L

        // Enough for a setup from cached metadata and the first dial write; a full command-map read may outlast it.
        const val SETUP_BOOST_MILLIS = 20_000L
        val SERVICE_UUID: UUID = UUID.fromString(WatchProtocol.SERVICE)
        val COMMAND_UUID: UUID = UUID.fromString(WatchProtocol.COMMAND)
        val EVENTS_UUID: UUID = UUID.fromString(WatchProtocol.EVENTS)

        /** Keep the fast connection interval all the time (quicker pushers, more watch battery). */
        fun fastResponse(context: Context): Boolean =
            context.getSharedPreferences("transport", Context.MODE_PRIVATE).getBoolean("fast", false)

        fun setFastResponse(context: Context, enabled: Boolean) {
            context.getSharedPreferences("transport", Context.MODE_PRIVATE).edit().putBoolean("fast", enabled).apply()
        }
        const val CONNECT_RETRY_MILLIS = 1_500L
        const val BOND_TIMEOUT_MILLIS = 60_000L
    }
}

/** A GATT request got no callback in time. Not a CancellationException, so callers report it. */
internal class GattTimeoutException(message: String) : IllegalStateException(message)
