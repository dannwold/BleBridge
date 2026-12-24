package com.chemo.blebridge

import android.annotation.SuppressLint
import android.app.*
import android.bluetooth.*
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import org.java_websocket.WebSocket
import org.java_websocket.handshake.ClientHandshake
import org.java_websocket.server.WebSocketServer
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetSocketAddress
import java.util.*

@SuppressLint("MissingPermission")
class BleBridgeService : Service() {

    companion object {
        const val ACTION_STOP = "com.chemo.blebridge.ACTION_STOP"
        private const val DEFAULT_MTU = 517
    }

    private var gatt: BluetoothGatt? = null
    private var server: BridgeWsServer? = null
    private var activeClient: WebSocket? = null
    private val clientLock = Any()

    private val adapter: BluetoothAdapter? by lazy {
        (getSystemService(BLUETOOTH_SERVICE) as BluetoothManager).adapter
    }
    private val CCCD_UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

    override fun onCreate() {
        super.onCreate()
        val notification = createNotification("BLE Bridge listening on ws://127.0.0.1:8765")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else {
            startForeground(1, notification)
        }
        server = BridgeWsServer(8765).apply {
            isReuseAddr = true
            // Automatically detect dead/hung TCP clients every 15s using WebSocket ping/pong
            connectionLostTimeout = 15
            start()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        try {
            server?.stop(1000)
        } catch (_: Exception) {}
        synchronized(clientLock) {
            activeClient = null
        }
        try {
            adapter?.bluetoothLeScanner?.stopScan(scanCallback)
        } catch (_: Exception) {}
        gatt?.close()
        gatt = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotification(text: String): Notification {
        val chId = "ble_bridge_ch"
        if (Build.VERSION.SDK_INT >= 26) {
            val ch = NotificationChannel(chId, "BLE Bridge", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }

        val stopIntent = Intent(this, BleBridgeService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            0,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val openIntent = Intent(this, MainActivity::class.java)
        val openPendingIntent = PendingIntent.getActivity(
            this,
            1,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return Notification.Builder(this, chId)
            .setContentTitle("BleBridge Active")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentIntent(openPendingIntent)
            .addAction(
                Notification.Action.Builder(
                    null,
                    "STOP",
                    stopPendingIntent
                ).build()
            )
            .build()
    }

    private fun broadcast(json: JSONObject) {
        server?.broadcast(json.toString())
    }

    private fun findChar(uuidStr: String): BluetoothGattCharacteristic? {
        val target = UUID.fromString(uuidStr)
        return gatt?.services?.flatMap { it.characteristics }?.find { it.uuid == target }
    }

    private fun ByteArray.toHex() = joinToString("") { "%02X".format(it) }
    private fun String.hexToBytes() = replace(" ", "").replace("-", "").chunked(2)
        .map { it.toInt(16).toByte() }.toByteArray()

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val rec = result.scanRecord
            val bestName = rec?.deviceName ?: result.device.name ?: ""

            val mfg = JSONArray()
            rec?.manufacturerSpecificData?.let { sparse ->
                for (i in 0 until sparse.size()) {
                    mfg.put("0x%04X".format(sparse.keyAt(i)))
                }
            }

            val svcs = JSONArray()
            rec?.serviceUuids?.forEach { svcs.put(it.uuid.toString()) }

            broadcast(JSONObject().apply {
                put("event", "scan_result")
                put("mac", result.device.address)
                put("name", bestName)
                put("rssi", result.rssi)
                put("mfg", mfg)
                put("services", svcs)
            })
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED) {
                broadcast(JSONObject().put("event", "connected").put("mac", g.device.address))
                // Request max BLE MTU first; fall back to immediate service discovery if rejected
                if (!g.requestMtu(DEFAULT_MTU)) {
                    g.discoverServices()
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                broadcast(JSONObject().put("event", "disconnected").put("mac", g.device.address))
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            broadcast(JSONObject().put("event", "mtu").put("mtu", mtu).put("status", status))
            if (g.services.isEmpty()) {
                g.discoverServices()
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            val list = JSONArray()
            g.services.forEach { svc ->
                svc.characteristics.forEach { ch -> list.put(ch.uuid.toString()) }
            }
            broadcast(JSONObject().put("event", "services").put("chars", list))
        }

        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            broadcast(JSONObject().put("event", "read").put("uuid", c.uuid.toString()).put("hex", value.toHex()))
        }

        @Deprecated("API < 33")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            onCharacteristicRead(g, c, c.value ?: ByteArray(0), status)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
            broadcast(JSONObject().put("event", "notify").put("uuid", c.uuid.toString()).put("hex", value.toHex()))
        }

        @Deprecated("API < 33")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            onCharacteristicChanged(g, c, c.value ?: ByteArray(0))
        }
    }

    inner class BridgeWsServer(port: Int) : WebSocketServer(InetSocketAddress("127.0.0.1", port)) {
        override fun onOpen(conn: WebSocket, handshake: ClientHandshake) {
            synchronized(clientLock) {
                // Force-drop any previous/stale client so the new client can immediately take over
                val prev = activeClient
                if (prev != null && prev != conn) {
                    try {
                        prev.send(JSONObject().put("event", "kicked").put("msg", "Replaced by new client").toString())
                    } catch (_: Exception) {}
                    try {
                        prev.close(4001, "Replaced by new client")
                    } catch (_: Exception) {}
                }
                activeClient = conn
            }
            conn.send(JSONObject().put("event", "ready").toString())
        }

        override fun onClose(conn: WebSocket, code: Int, reason: String, remote: Boolean) {
            synchronized(clientLock) {
                if (activeClient == conn) {
                    activeClient = null
                    // Stop any lingering scan so we don't leak radio/battery after a drop
                    try { adapter?.bluetoothLeScanner?.stopScan(scanCallback) } catch (_: Exception) {}
                }
            }
        }

        override fun onError(conn: WebSocket?, ex: Exception) {
            if (conn != null) {
                synchronized(clientLock) {
                    if (activeClient == conn) {
                        activeClient = null
                    }
                }
                try { conn.close() } catch (_: Exception) {}
            }
        }

        override fun onStart() {}

        override fun onMessage(conn: WebSocket, message: String) {
            try {
                val cmd = JSONObject(message)
                when (cmd.getString("cmd")) {
                    "ping" -> conn.send(JSONObject().put("event", "pong").toString())
                    "scan_start" -> adapter?.bluetoothLeScanner?.startScan(scanCallback)
                    "scan_stop" -> adapter?.bluetoothLeScanner?.stopScan(scanCallback)
                    "connect" -> {
                        val dev = adapter?.getRemoteDevice(cmd.getString("mac"))
                        gatt?.close()
                        gatt = dev?.connectGatt(this@BleBridgeService, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
                    }
                    "disconnect" -> {
                        gatt?.disconnect()
                        gatt?.close()
                        gatt = null
                    }
                    "mtu" -> {
                        val requested = cmd.optInt("value", DEFAULT_MTU)
                        gatt?.requestMtu(requested)
                    }
                    "read" -> findChar(cmd.getString("uuid"))?.let { gatt?.readCharacteristic(it) }
                    "write" -> {
                        val ch = findChar(cmd.getString("uuid")) ?: return
                        val data = cmd.getString("hex").hexToBytes()
                        val wType = if (cmd.optBoolean("response", false))
                            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                        else
                            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE

                        if (Build.VERSION.SDK_INT >= 33) {
                            gatt?.writeCharacteristic(ch, data, wType)
                        } else {
                            @Suppress("DEPRECATION")
                            ch.writeType = wType
                            @Suppress("DEPRECATION")
                            ch.value = data
                            @Suppress("DEPRECATION")
                            gatt?.writeCharacteristic(ch)
                        }
                    }
                    "notify" -> {
                        val ch = findChar(cmd.getString("uuid")) ?: return
                        val enable = cmd.optBoolean("enable", true)
                        gatt?.setCharacteristicNotification(ch, enable)
                        val desc = ch.getDescriptor(CCCD_UUID) ?: return
                        val valBytes = if (enable) BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                                       else BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
                        if (Build.VERSION.SDK_INT >= 33) {
                            gatt?.writeDescriptor(desc, valBytes)
                        } else {
                            @Suppress("DEPRECATION")
                            desc.value = valBytes
                            @Suppress("DEPRECATION")
                            gatt?.writeDescriptor(desc)
                        }
                    }
                }
            } catch (e: Exception) {
                conn.send(JSONObject().put("event", "error").put("msg", e.message).toString())
            }
        }
    }
}
