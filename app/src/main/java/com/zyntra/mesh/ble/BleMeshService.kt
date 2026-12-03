package com.zyntra.mesh.ble

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.zyntra.mesh.crypto.IdentityManager
import com.zyntra.mesh.data.MeshDatabase
import com.zyntra.mesh.data.PowerMode
import com.zyntra.mesh.data.StorageJanitor
import com.zyntra.mesh.data.UserSettings
import com.zyntra.mesh.data.ZyntraPreferences
import com.zyntra.mesh.protocol.ChunkTransferAssembler
import com.zyntra.mesh.protocol.MeshConstants
import com.zyntra.mesh.protocol.MeshPacket
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap

/**
 * Shared singleton coordinator bridging BleMeshService, MeshRouter, Database, and UI.
 * Ensures switching between Normal and Rescue modes NEVER drops BLE mesh connections.
 */
object MeshEngine {
    @Volatile
    private var initialized = false

    lateinit var database: MeshDatabase
        private set
    lateinit var identityManager: IdentityManager
        private set
    lateinit var preferences: ZyntraPreferences
        private set
    lateinit var janitor: StorageJanitor
        private set
    lateinit var router: MeshRouter
        private set

    @Volatile
    var connectionPool: BleConnectionPoolManager? = null
        internal set

    @Volatile
    private var appContext: Context? = null

    @Synchronized
    fun ensureInitialized(context: Context) {
        if (initialized) return
        val app = context.applicationContext
        appContext = app
        database = MeshDatabase.getInstance(app)
        identityManager = IdentityManager(app)
        preferences = ZyntraPreferences(app)
        janitor = StorageJanitor(app, database.meshDao())
        router = MeshRouter(
            context = app,
            dao = database.meshDao(),
            identityManager = identityManager,
            janitor = janitor,
            onAcquireRelayWakeLock = { acquireBriefWakeLock(app) },
            onSosAlertReceived = { sender, msg -> postSosNotification(app, sender, msg) }
        )
        router.startMaintenanceLoops()
        router.meshScope.launch {
            preferences.settingsFlow.collect { settings ->
                router.updateSettings(settings)
            }
        }
        janitor.enforceMediaCap()
        initialized = true
    }

    internal fun onChunkAckFromRouter(ack: ChunkTransferAssembler.ChunkAckFrame) {
        connectionPool?.onChunkAckReceived(ack)
    }

    fun startMeshService(context: Context) {
        ensureInitialized(context)
        val intent = Intent(context.applicationContext, BleMeshService::class.java)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ContextCompat.startForegroundService(context.applicationContext, intent)
            } else {
                context.applicationContext.startService(intent)
            }
        }
    }

    suspend fun performPanicWipe() {
        val dao = database.meshDao()
        dao.wipeAllMessages()
        dao.wipeAllPeers()
        dao.wipeAllRooms()
        dao.wipeAllOutbox()
        dao.wipeAllCouriers()
        dao.wipeAllGossip()
        janitor.wipeAllMediaFiles()
        preferences.clearAllPreferences()
        router.clearSessionCachesForPanicWipe()
        connectionPool?.disconnectAll()
        identityManager.panicWipeAndRegenerate()
    }

    private fun acquireBriefWakeLock(context: Context) {
        runCatching {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "zyntra:mesh_relay_burst")
            wl.setReferenceCounted(false)
            wl.acquire(4_000L) // Brief wake lock strictly bounded to relay burst
        }
    }

    private fun postSosNotification(context: Context, sender: String, message: String) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                BleMeshService.CHANNEL_SOS_ID,
                context.getString(R.string.notification_channel_sos),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = context.getString(R.string.notification_channel_sos_desc)
                enableVibration(true)
            }
            nm.createNotificationChannel(channel)
        }
        val tapIntent = PendingIntent.getActivity(
            context,
            202,
            Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val notification = NotificationCompat.Builder(context, BleMeshService.CHANNEL_SOS_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle("SOS ALERT: $sender")
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setContentIntent(tapIntent)
            .build()
        runCatching { nm.notify((System.currentTimeMillis() % 10_000).toInt() + 1000, notification) }
    }
}

/**
 * Persistent ForegroundService (FOREGROUND_SERVICE_CONNECTED_DEVICE) running the Pure BLE
 * Peripheral GATT Server + Central 6-link Ephemeral GATT Pool + Hybrid BT 5.0 AE Advertiser/Scanner.
 */
class BleMeshService : Service() {

    companion object {
        const val CHANNEL_MESH_ID = "zyntra_ble_mesh_channel"
        const val CHANNEL_SOS_ID = "zyntra_sos_alert_channel"
        private const val NOTIFICATION_ID = 7001
    }

    private var bluetoothManager: BluetoothManager? = null
    private var bluetoothAdapter: BluetoothAdapter? = null
    private var gattServer: BluetoothGattServer? = null
    private var rxNotifyCharacteristic: BluetoothGattCharacteristic? = null
    private var advertiserScanner: BleAdvertiserScanner? = null
    private var poolManager: BleConnectionPoolManager? = null

    private var beaconLoopJob: Job? = null
    private var settingsWatchJob: Job? = null
    private val subscribedCentrals = ConcurrentHashMap<String, BluetoothDevice>()
    private val serverIncomingBuffers = ConcurrentHashMap<String, ByteArrayOutputStream>()

    override fun onCreate() {
        super.onCreate()
        MeshEngine.ensureInitialized(this)
        startAsForeground()
        initializeBleStack()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startAsForeground()
        if (advertiserScanner == null) {
            initializeBleStack()
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        beaconLoopJob?.cancel()
        settingsWatchJob?.cancel()
        advertiserScanner?.stopAll()
        poolManager?.disconnectAll()
        closeGattServer()
        MeshEngine.router.updateRadioState(
            running = false,
            btEnabled = bluetoothAdapter?.isEnabled == true,
            extendedAdv = false,
            activeLinks = 0
        )
        super.onDestroy()
    }

    private fun startAsForeground() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_MESH_ID,
                getString(R.string.notification_channel_mesh),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notification_channel_mesh_desc)
            }
            nm.createNotificationChannel(channel)
        }

        val openApp = PendingIntent.getActivity(
            this,
            101,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_MESH_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("Zyntra BLE Mesh Active")
            .setContentText("Offline multi-hop relay & emergency receiver running")
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openApp)
            .build()

        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun initializeBleStack() {
        bluetoothManager = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        bluetoothAdapter = bluetoothManager?.adapter

        val router = MeshEngine.router
        val pool = BleConnectionPoolManager(
            context = this,
            scope = router.meshScope,
            onPacketReceived = { packet, fromPeer, rssi ->
                router.onIncomingPacket(packet, fromPeer, rssi)
            },
            onLinkCountChanged = { count ->
                router.updateRadioState(
                    running = true,
                    btEnabled = bluetoothAdapter?.isEnabled == true,
                    extendedAdv = advertiserScanner?.isExtendedAdvertisingSupported == true,
                    activeLinks = count
                )
            }
        )
        poolManager = pool
        MeshEngine.connectionPool = pool

        val advScan = BleAdvertiserScanner(
            bluetoothAdapter = bluetoothAdapter,
            scope = router.meshScope,
            onBeaconDiscovered = { beacon, device, rssi ->
                pool.registerDiscoveredPeer(beacon.peerIdHex, device, rssi)
                router.onCompactBeaconSeen(beacon.peerIdHex, beacon.callsign, beacon.batteryPct, rssi)
            },
            onExtendedPacketDiscovered = { packet, device, rssi ->
                pool.registerDiscoveredPeer(packet.originPeerIdHex, device, rssi)
                router.onIncomingPacket(packet, packet.originPeerIdHex, rssi)
            }
        )
        advertiserScanner = advScan

        openGattServer()

        router.attachTransport(
            transmitPacket = { packet, excludePeerId, highPriority ->
                // 1. Connectionless Bluetooth 5.0 AE broadcast when supported & packet fits
                advScan.advertiseConnectionlessPacket(packet, highPriority)
                // 2. Active Central GATT Pool (up to 6 links)
                if (!packet.isBroadcast && pool.isDirectlyReachable(packet.targetPeerIdHex)) {
                    pool.sendPacketToPeer(packet.targetPeerIdHex, packet)
                } else if (packet.routePath.isNotEmpty()) {
                    val nextHopHex = packet.routePath.first().joinToString("") { "%02x".format(it) }
                    val sentDirect = if (pool.isDirectlyReachable(nextHopHex)) {
                        pool.sendPacketToPeer(nextHopHex, packet)
                    } else {
                        false
                    }
                    if (!sentDirect) {
                        pool.broadcastToConnectedLinks(packet, excludePeerId)
                    }
                } else {
                    pool.broadcastToConnectedLinks(packet, excludePeerId)
                }
                // 3. Notify any subscribed GATT Server centrals
                notifySubscribedCentrals(packet)
            },
            sendMediaChunks = { peerIdHex, originId, targetId, transferId, chunks, ttl ->
                pool.sendChunkedMediaToPeer(peerIdHex, originId, targetId, transferId, chunks, ttl)
            },
            isDirectPeer = { peerIdHex ->
                pool.isDirectlyReachable(peerIdHex)
            }
        )

        advScan.startAdaptiveScanning()
        router.updateRadioState(
            running = true,
            btEnabled = bluetoothAdapter?.isEnabled == true,
            extendedAdv = advScan.isExtendedAdvertisingSupported,
            activeLinks = pool.activeLinkCount.value
        )

        settingsWatchJob?.cancel()
        settingsWatchJob = router.meshScope.launch {
            MeshEngine.preferences.settingsFlow.collect { settings ->
                advScan.updatePowerMode(settings.powerMode)
            }
        }

        startHeartbeatBeaconLoop()
    }

    private fun startHeartbeatBeaconLoop() {
        beaconLoopJob?.cancel()
        beaconLoopJob = MeshEngine.router.meshScope.launch {
            while (isActive) {
                val settings: UserSettings = runCatching {
                    MeshEngine.preferences.settingsFlow.first()
                }.getOrDefault(UserSettings())
                val batteryPct = readBatteryPercent()
                MeshEngine.router.updateBattery(batteryPct)
                val id = MeshEngine.identityManager.current

                if (!settings.isStealthMode) {
                    advertiserScanner?.advertiseBeacon(
                        peerIdBytes = id.peerIdBytes,
                        batteryPct = batteryPct,
                        isRescueMode = settings.isRescueMode,
                        callsign = settings.callsign
                    )
                    val announce = MeshEngine.router.buildAnnouncePacket()
                    poolManager?.broadcastToConnectedLinks(announce)
                    notifySubscribedCentrals(announce)
                } else {
                    advertiserScanner?.stopAdvertising()
                }

                poolManager?.pruneStaleRadioTargets()
                MeshEngine.router.updateRadioState(
                    running = true,
                    btEnabled = bluetoothAdapter?.isEnabled == true,
                    extendedAdv = advertiserScanner?.isExtendedAdvertisingSupported == true,
                    activeLinks = poolManager?.activeLinkCount?.value ?: 0
                )
                delay(settings.powerMode.beaconIntervalMs)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun openGattServer() {
        val manager = bluetoothManager ?: return
        val callback = object : BluetoothGattServerCallback() {
            override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
                if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    subscribedCentrals.remove(device.address)
                    serverIncomingBuffers.remove(device.address)
                }
            }

            override fun onCharacteristicWriteRequest(
                device: BluetoothDevice,
                requestId: Int,
                characteristic: BluetoothGattCharacteristic,
                preparedWrite: Boolean,
                responseNeeded: Boolean,
                offset: Int,
                value: ByteArray?
            ) {
                if (responseNeeded) {
                    runCatching {
                        gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, null)
                    }
                }
                if (characteristic.uuid == MeshConstants.CHAR_TX_UUID && value != null) {
                    processIncomingServerFrame(device.address, value)
                }
            }

            override fun onDescriptorWriteRequest(
                device: BluetoothDevice,
                requestId: Int,
                descriptor: BluetoothGattDescriptor,
                preparedWrite: Boolean,
                responseNeeded: Boolean,
                offset: Int,
                value: ByteArray?
            ) {
                if (descriptor.uuid == MeshConstants.CCCD_UUID && value != null) {
                    if (value.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)) {
                        subscribedCentrals[device.address] = device
                    } else {
                        subscribedCentrals.remove(device.address)
                    }
                }
                if (responseNeeded) {
                    runCatching {
                        gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, null)
                    }
                }
            }
        }

        val server = runCatching { manager.openGattServer(this, callback) }.getOrNull() ?: return
        val service = BluetoothGattService(MeshConstants.SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY)

        val txChar = BluetoothGattCharacteristic(
            MeshConstants.CHAR_TX_UUID,
            BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_WRITE
        )
        val rxChar = BluetoothGattCharacteristic(
            MeshConstants.CHAR_RX_UUID,
            BluetoothGattCharacteristic.PROPERTY_NOTIFY or BluetoothGattCharacteristic.PROPERTY_READ,
            BluetoothGattCharacteristic.PERMISSION_READ
        )
        rxChar.addDescriptor(
            BluetoothGattDescriptor(
                MeshConstants.CCCD_UUID,
                BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE
            )
        )
        service.addCharacteristic(txChar)
        service.addCharacteristic(rxChar)
        runCatching { server.addService(service) }
        gattServer = server
        rxNotifyCharacteristic = rxChar
    }

    private fun processIncomingServerFrame(deviceKey: String, bytes: ByteArray) {
        val buf = serverIncomingBuffers.computeIfAbsent(deviceKey) { ByteArrayOutputStream() }
        synchronized(buf) {
            buf.write(bytes)
            val current = buf.toByteArray()
            if (current.size < 4) return
            val expected = ByteBuffer.wrap(current, 0, 4).order(ByteOrder.BIG_ENDIAN).int
            if (expected in 1..(2 * 1024 * 1024) && current.size >= 4 + expected) {
                val packetData = current.copyOfRange(4, 4 + expected)
                val leftover = current.copyOfRange(4 + expected, current.size)
                buf.reset()
                if (leftover.isNotEmpty()) buf.write(leftover)
                MeshPacket.decode(packetData)?.let { packet ->
                    MeshEngine.router.onIncomingPacket(packet, packet.originPeerIdHex, -65)
                }
            } else if (expected <= 0 || expected > 2 * 1024 * 1024) {
                buf.reset()
            }
        }
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun notifySubscribedCentrals(packet: MeshPacket) {
        val server = gattServer ?: return
        val rxChar = rxNotifyCharacteristic ?: return
        if (subscribedCentrals.isEmpty()) return

        val encoded = packet.encode()
        val framed = ByteBuffer.allocate(4 + encoded.size).order(ByteOrder.BIG_ENDIAN)
            .putInt(encoded.size)
            .put(encoded)
            .array()

        val maxSlice = 180
        for (device in subscribedCentrals.values) {
            var offset = 0
            while (offset < framed.size) {
                val end = minOf(offset + maxSlice, framed.size)
                val slice = framed.copyOfRange(offset, end)
                runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        server.notifyCharacteristicChanged(device, rxChar, false, slice)
                    } else {
                        rxChar.value = slice
                        server.notifyCharacteristicChanged(device, rxChar, false)
                    }
                }
                offset = end
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun closeGattServer() {
        runCatching { gattServer?.close() }
        gattServer = null
        subscribedCentrals.clear()
        serverIncomingBuffers.clear()
    }

    private fun readBatteryPercent(): Int {
        val bm = getSystemService(Context.BATTERY_SERVICE) as? BatteryManager ?: return 100
        val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        return if (pct in 0..100) pct else 100
    }
}
