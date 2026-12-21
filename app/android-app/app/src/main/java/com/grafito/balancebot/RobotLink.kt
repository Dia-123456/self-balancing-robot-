package com.grafito.balancebot

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

/**
 * BLE link to board A. Android allows one write in flight, so every write
 * goes through pump(): commands first, then the newest value of each changed
 * setting, then the tilt sample. pump() is called at the phone's tilt rate.
 */
@SuppressLint("MissingPermission")
class RobotLink(
    private val ctx: Context,
    private val onStatusText: (String) -> Unit,
    private val onReady: () -> Unit,
    private val onStatus: (Status) -> Unit,
) {
    private var gatt: BluetoothGatt? = null
    private var rxChar: BluetoothGattCharacteristic? = null
    @Volatile var ready = false; private set
    val connecting get() = gatt != null
    private val busy = AtomicBoolean(false)
    @Volatile private var busySinceNs = 0L
    private val commands = ConcurrentLinkedQueue<ByteArray>()
    private val params = ConcurrentHashMap<Int, Float>()      // newest value per setting
    private val main = Handler(Looper.getMainLooper())

    fun command(b: ByteArray) { if (ready) commands.add(b) }
    fun param(id: Int, v: Float) { if (ready) params[id] = v }

    /** Send one packet if the link is free. tilt() builds the tilt packet when nothing else is waiting. */
    fun pump(tilt: () -> ByteArray) {
        if (!ready) return
        if (busy.get() && System.nanoTime() - busySinceNs > 100_000_000L) busy.set(false)  // lost callback
        if (!busy.compareAndSet(false, true)) return
        busySinceNs = System.nanoTime()
        val pkt = commands.poll() ?: params.keys.firstOrNull()?.let { id ->
            params.remove(id)?.let { Proto.param(id, it) }
        } ?: tilt()
        if (!write(pkt)) busy.set(false)
    }

    @Suppress("DEPRECATION")
    private fun write(data: ByteArray): Boolean {
        val g = gatt ?: return false
        val c = rxChar ?: return false
        return if (Build.VERSION.SDK_INT >= 33) {
            g.writeCharacteristic(c, data, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE) == 0
        } else {
            c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            c.value = data
            g.writeCharacteristic(c)
        }
    }

    fun connect() {
        val adapter = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager).adapter
        if (adapter == null || !adapter.isEnabled) { onStatusText("Turn Bluetooth on, then tap Connect."); return }
        val scanner = adapter.bluetoothLeScanner
        onStatusText("Searching for the robot…")
        val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(Proto.SVC)).build()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        val cb = object : ScanCallback() {
            override fun onScanResult(type: Int, r: ScanResult) {
                scanner.stopScan(this)
                if (gatt == null) open(r.device)
            }
            override fun onScanFailed(errorCode: Int) { onStatusText("Search failed ($errorCode). Try again.") }
        }
        scanner.startScan(listOf(filter), settings, cb)
        main.postDelayed({
            if (gatt == null) { scanner.stopScan(cb); onStatusText("Robot not found. Is board A powered?") }
        }, 10_000)
    }

    private fun open(d: BluetoothDevice) {
        onStatusText("Connecting…")
        gatt = d.connectGatt(ctx, false, cb, BluetoothDevice.TRANSPORT_LE)
    }

    /** Stops the robot first, then closes the link. */
    fun disconnect() {
        if (ready) {
            // Stop everything; pump() keeps running at the tilt rate and sends these
            // during the 150 ms before the link closes.
            commands.clear(); params.clear()
            commands.add(Proto.arm(false)); commands.add(Proto.motor(1, false, 0f)); commands.add(Proto.motor(2, false, 0f))
        }
        main.postDelayed({
            ready = false
            gatt?.disconnect(); gatt?.close(); gatt = null; rxChar = null
        }, 150)
        onStatusText("Not connected")
    }

    private val cb = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
                g.requestMtu(64)                            // status packets are 54 bytes
            } else {
                ready = false
                g.close(); if (gatt == g) gatt = null
                onStatusText("Disconnected. The robot stops by itself.")
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) { g.discoverServices() }

        @Suppress("DEPRECATION")
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            val svc = g.getService(Proto.SVC) ?: run { onStatusText("This device is not the balance robot."); return }
            rxChar = svc.getCharacteristic(Proto.RX)
            val tx = svc.getCharacteristic(Proto.TX)
            g.setCharacteristicNotification(tx, true)
            val d = tx.getDescriptor(Proto.CCCD)
            if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            else { d.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE; g.writeDescriptor(d) }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            commands.clear(); params.clear()
            busy.set(false)
            ready = true
            onStatusText("Connected")
            main.post(onReady)                              // the app pushes its settings
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            busy.set(false)
        }

        @Deprecated("Android 12 and older")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            @Suppress("DEPRECATION") Status.parse(c.value)?.let { s -> main.post { onStatus(s) } }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            Status.parse(value)?.let { s -> main.post { onStatus(s) } }
        }
    }
}
