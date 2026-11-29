// SPDX-License-Identifier: GPL-3.0-only
package org.openscenicride.app.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.openscenicride.app.log.AppLog
import java.util.UUID

/**
 * Small coroutine wrapper around [BluetoothGatt]. Android only allows one GATT operation at a
 * time, so every read and write goes through [runOp], which runs them one after another.
 * Notifications and indications arrive on [notifications].
 */
@SuppressLint("MissingPermission")
class GattClient(private val context: Context, val device: BluetoothDevice) {

    enum class State { DISCONNECTED, CONNECTING, CONNECTED }

    class Notification(val uuid: UUID, val value: ByteArray)

    private class OpResult(val status: Int, val value: ByteArray? = null)

    private enum class Kind { READ, WRITE, DESCRIPTOR }

    private class Pending(val kind: Kind, val uuid: UUID?, val deferred: CompletableDeferred<OpResult>)

    private val opMutex = Mutex()

    @Volatile private var gatt: BluetoothGatt? = null
    @Volatile private var pending: Pending? = null
    @Volatile private var connectWaiter: CompletableDeferred<Boolean>? = null
    @Volatile private var discoverWaiter: CompletableDeferred<Boolean>? = null

    private val _state = MutableStateFlow(State.DISCONNECTED)
    val state: StateFlow<State> = _state.asStateFlow()

    private val _notifications = MutableSharedFlow<Notification>(
        extraBufferCapacity = 256,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val notifications: SharedFlow<Notification> = _notifications.asSharedFlow()

    private fun completePending(kind: Kind, uuid: UUID?, result: OpResult) {
        val p = pending ?: return
        if (p.kind == kind && (p.uuid == null || p.uuid == uuid)) p.deferred.complete(result)
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            AppLog.d(TAG, "Connection state: ${stateName(newState)} (status ${gattStatusName(status)})")
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    _state.value = State.CONNECTED
                    connectWaiter?.complete(true)
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    _state.value = State.DISCONNECTED
                    connectWaiter?.complete(false)
                    discoverWaiter?.complete(false)
                    pending?.deferred?.complete(OpResult(STATUS_DISCONNECTED))
                }
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            AppLog.d(TAG, "Service discovery finished (status ${gattStatusName(status)})")
            discoverWaiter?.complete(status == BluetoothGatt.GATT_SUCCESS)
        }

        override fun onCharacteristicRead(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
            status: Int,
        ) {
            completePending(Kind.READ, characteristic.uuid, OpResult(status, value.copyOf()))
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            completePending(Kind.WRITE, characteristic.uuid, OpResult(status))
        }

        override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            completePending(Kind.DESCRIPTOR, descriptor.characteristic?.uuid, OpResult(status))
        }

        override fun onCharacteristicChanged(
            g: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) {
            _notifications.tryEmit(Notification(characteristic.uuid, value.copyOf()))
        }

        // Android 12 and older only call these older variants, with the value stored in the
        // characteristic. From Android 13 on, the variants above are called instead.

        @Deprecated("Called on Android 12 and older")
        override fun onCharacteristicRead(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return
            @Suppress("DEPRECATION")
            val value = characteristic.value?.copyOf()
            completePending(Kind.READ, characteristic.uuid, OpResult(status, value))
        }

        @Deprecated("Called on Android 12 and older")
        override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return
            @Suppress("DEPRECATION")
            val value = characteristic.value?.copyOf() ?: return
            _notifications.tryEmit(Notification(characteristic.uuid, value))
        }
    }

    suspend fun connect(timeoutMs: Long = 12_000): Boolean {
        val waiter = CompletableDeferred<Boolean>()
        connectWaiter = waiter
        _state.value = State.CONNECTING
        AppLog.d(TAG, "Connecting to ${device.address}")
        val g = try {
            device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        } catch (e: SecurityException) {
            AppLog.e(TAG, "Missing Bluetooth permission", e)
            null
        }
        if (g == null) {
            _state.value = State.DISCONNECTED
            connectWaiter = null
            return false
        }
        gatt = g
        val ok = withTimeoutOrNull(timeoutMs) { waiter.await() } ?: false
        connectWaiter = null
        if (!ok) {
            AppLog.w(TAG, "Connection attempt failed or timed out")
            close()
        } else {
            g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
        }
        return ok
    }

    suspend fun discoverServices(timeoutMs: Long = 15_000): List<BluetoothGattService>? {
        val g = gatt ?: return null
        val waiter = CompletableDeferred<Boolean>()
        discoverWaiter = waiter
        if (!g.discoverServices()) {
            discoverWaiter = null
            AppLog.w(TAG, "discoverServices() could not be started")
            return null
        }
        val ok = withTimeoutOrNull(timeoutMs) { waiter.await() } ?: false
        discoverWaiter = null
        return if (ok) g.services else null
    }

    fun service(uuid: UUID): BluetoothGattService? = gatt?.getService(uuid)

    suspend fun read(characteristic: BluetoothGattCharacteristic): ByteArray? {
        val r = runOp(Kind.READ, characteristic.uuid) { it.readCharacteristic(characteristic) }
        return if (r != null && r.status == BluetoothGatt.GATT_SUCCESS) r.value else null
    }

    /**
     * Writes [value]. With [withResponse] the bike confirms every write, which is what Domyos
     * consoles expect; characteristics that only support unconfirmed writes fall back to those.
     */
    suspend fun write(characteristic: BluetoothGattCharacteristic, value: ByteArray, withResponse: Boolean = true): Boolean {
        val canConfirm = (characteristic.properties and BluetoothGattCharacteristic.PROPERTY_WRITE) != 0
        val type = if (withResponse && canConfirm) {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        }
        val r = runOp(Kind.WRITE, characteristic.uuid) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                it.writeCharacteristic(characteristic, value, type) == BluetoothStatusCodes.SUCCESS
            } else {
                legacyWrite(it, characteristic, value, type)
            }
        }
        return r != null && r.status == BluetoothGatt.GATT_SUCCESS
    }

    /** Subscribes to notifications, or to indications when the characteristic only offers those. */
    suspend fun enableNotifications(characteristic: BluetoothGattCharacteristic): Boolean {
        val g = gatt ?: return false
        val props = characteristic.properties
        val indicate = (props and BluetoothGattCharacteristic.PROPERTY_NOTIFY) == 0 &&
            (props and BluetoothGattCharacteristic.PROPERTY_INDICATE) != 0
        val kind = if (indicate) "Indications" else "Notifications"
        if (!g.setCharacteristicNotification(characteristic, true)) {
            AppLog.w(TAG, "$kind could not be enabled locally for ${Uuids.describe(characteristic.uuid)}")
            return false
        }
        val cccd = characteristic.getDescriptor(Uuids.CCCD)
        if (cccd == null) {
            AppLog.w(TAG, "${Uuids.describe(characteristic.uuid)} has no CCCD descriptor")
            return true
        }
        val value = if (indicate) {
            BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        } else {
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        }
        val r = runOp(Kind.DESCRIPTOR, characteristic.uuid) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                it.writeDescriptor(cccd, value) == BluetoothStatusCodes.SUCCESS
            } else {
                legacyWriteDescriptor(it, cccd, value)
            }
        }
        val ok = r != null && r.status == BluetoothGatt.GATT_SUCCESS
        AppLog.d(TAG, "$kind for ${Uuids.describe(characteristic.uuid)}: ${if (ok) "on" else "FAILED"}")
        return ok
    }

    private suspend fun runOp(
        kind: Kind,
        uuid: UUID?,
        timeoutMs: Long = 3_000,
        start: (BluetoothGatt) -> Boolean,
    ): OpResult? = opMutex.withLock {
        val g = gatt
        if (g == null || _state.value != State.CONNECTED) return@withLock null
        val deferred = CompletableDeferred<OpResult>()
        pending = Pending(kind, uuid, deferred)
        val started = try {
            start(g)
        } catch (e: SecurityException) {
            AppLog.e(TAG, "Missing Bluetooth permission", e)
            false
        }
        if (!started) {
            pending = null
            AppLog.w(TAG, "GATT ${kind.name.lowercase()} on $uuid could not be started")
            return@withLock null
        }
        val result = withTimeoutOrNull(timeoutMs) { deferred.await() }
        pending = null
        if (result == null) AppLog.w(TAG, "GATT ${kind.name.lowercase()} on $uuid timed out")
        result
    }

    // Android 12 and older: the value travels in the characteristic or descriptor object.

    @Suppress("DEPRECATION")
    private fun legacyWrite(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray, type: Int): Boolean {
        ch.writeType = type
        ch.value = value
        return g.writeCharacteristic(ch)
    }

    @Suppress("DEPRECATION")
    private fun legacyWriteDescriptor(g: BluetoothGatt, d: BluetoothGattDescriptor, value: ByteArray): Boolean {
        d.value = value
        return g.writeDescriptor(d)
    }

    fun disconnect() {
        try {
            gatt?.disconnect()
        } catch (e: SecurityException) {
            AppLog.e(TAG, "Missing Bluetooth permission", e)
        }
    }

    fun close() {
        val g = gatt
        gatt = null
        try {
            g?.close()
        } catch (e: SecurityException) {
            AppLog.e(TAG, "Missing Bluetooth permission", e)
        }
        _state.value = State.DISCONNECTED
        pending?.deferred?.complete(OpResult(STATUS_DISCONNECTED))
        connectWaiter?.complete(false)
        discoverWaiter?.complete(false)
    }

    companion object {
        private const val TAG = "GATT"
        private const val STATUS_DISCONNECTED = -1

        fun stateName(state: Int): String = when (state) {
            BluetoothProfile.STATE_CONNECTED -> "connected"
            BluetoothProfile.STATE_CONNECTING -> "connecting"
            BluetoothProfile.STATE_DISCONNECTING -> "disconnecting"
            BluetoothProfile.STATE_DISCONNECTED -> "disconnected"
            else -> "state $state"
        }

        fun gattStatusName(status: Int): String = when (status) {
            0 -> "0 success"
            8 -> "8 connection timeout"
            19 -> "19 disconnected by the bike"
            22 -> "22 disconnected by the phone"
            62 -> "62 connection could not be established"
            133 -> "133 generic error (often: bike asleep or busy with another app)"
            else -> status.toString()
        }

        fun propertiesName(props: Int): String = buildList {
            if (props and BluetoothGattCharacteristic.PROPERTY_READ != 0) add("read")
            if (props and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) add("write")
            if (props and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE != 0) add("write-no-response")
            if (props and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0) add("notify")
            if (props and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0) add("indicate")
        }.joinToString(",")
    }
}
