package com.zyntra.mesh.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.AdvertisingSet
import android.bluetooth.le.AdvertisingSetCallback
import android.bluetooth.le.AdvertisingSetParameters
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.os.Build
import android.os.ParcelUuid
import com.zyntra.mesh.data.PowerMode
import com.zyntra.mesh.protocol.AdvFrameCodec
import com.zyntra.mesh.protocol.MeshConstants
import com.zyntra.mesh.protocol.MeshPacket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Hybrid Connectionless BLE Advertising (Bluetooth 5.0 Extended Advertising + Legacy BLE 4.2 fallback)
 * and Adaptive Scan Window scheduler for 50-200+ crowd scale without hitting Android scan throttling.
 */
class BleAdvertiserScanner(
    private val bluetoothAdapter: BluetoothAdapter?,
    private val scope: CoroutineScope,
    private val onBeaconDiscovered: (AdvFrameCodec.CompactBeacon, BluetoothDevice, Int) -> Unit,
    private val onExtendedPacketDiscovered: (MeshPacket, BluetoothDevice, Int) -> Unit
) {

    @Volatile
    private var isScanning = false

    @Volatile
    private var scanLoopJob: Job? = null

    @Volatile
    private var currentPowerMode: PowerMode = PowerMode.BALANCED

    @Volatile
    private var activeAdvertisingSet: AdvertisingSet? = null

    @Volatile
    private var activeAdvSetCallback: AdvertisingSetCallback? = null

    val isExtendedAdvertisingSupported: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            runCatching { bluetoothAdapter?.isLeExtendedAdvertisingSupported == true }.getOrDefault(false)

    private val legacyAdvertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) = Unit
        override fun onStartFailure(errorCode: Int) = Unit
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            handleScanResult(result)
        }

        override fun onBatchScanResults(results: MutableList<ScanResult>) {
            results.forEach { handleScanResult(it) }
        }

        override fun onScanFailed(errorCode: Int) {
            isScanning = false
        }
    }

    private fun handleScanResult(result: ScanResult) {
        val record = result.scanRecord ?: return
        val mfg = record.getManufacturerSpecificData(MeshConstants.MANUFACTURER_ID) ?: return
        if (mfg.isEmpty()) return
        when (mfg[0]) {
            AdvFrameCodec.FRAME_BEACON -> {
                AdvFrameCodec.decodeCompactBeacon(mfg)?.let { beacon ->
                    onBeaconDiscovered(beacon, result.device, result.rssi)
                }
            }
            AdvFrameCodec.FRAME_EXTENDED_PACKET -> {
                AdvFrameCodec.decodeExtendedPacket(mfg)?.let { packet ->
                    onExtendedPacketDiscovered(packet, result.device, result.rssi)
                }
            }
        }
    }

    fun updatePowerMode(mode: PowerMode) {
        currentPowerMode = mode
    }

    /**
     * Runs adaptive duty-cycled BLE scanning windows tuned to the active PowerMode.
     */
    fun startAdaptiveScanning() {
        if (scanLoopJob?.isActive == true) return
        scanLoopJob = scope.launch {
            while (isActive) {
                if (bluetoothAdapter?.isEnabled == true) {
                    startScanWindow()
                    delay(currentPowerMode.scanWindowMs)
                    stopScanWindow()
                    delay(currentPowerMode.scanIntervalMs)
                } else {
                    stopScanWindow()
                    delay(5_000L)
                }
            }
        }
    }

    fun stopAll() {
        scanLoopJob?.cancel()
        scanLoopJob = null
        stopScanWindow()
        stopAdvertising()
    }

    /**
     * Broadcasts a compact heartbeat beacon (Bluetooth 5.0 AE if supported, else Legacy BLE 4.2).
     */
    @SuppressLint("MissingPermission")
    fun advertiseBeacon(
        peerIdBytes: ByteArray,
        batteryPct: Int,
        isRescueMode: Boolean,
        callsign: String
    ) {
        val payload = AdvFrameCodec.encodeCompactBeacon(peerIdBytes, batteryPct, isRescueMode, callsign)
        advertiseManufacturerFrame(payload, highPower = isRescueMode)
    }

    /**
     * Broadcasts a connectionless MeshPacket (#mesh text or SOS) over Bluetooth 5.0 AE
     * when supported and payload fits within the 220-byte AE ceiling.
     */
    @SuppressLint("MissingPermission")
    fun advertiseConnectionlessPacket(packet: MeshPacket, highPower: Boolean): Boolean {
        val frame = AdvFrameCodec.encodeExtendedPacket(packet)
        if (isExtendedAdvertisingSupported && frame.size <= 220) {
            advertiseManufacturerFrame(frame, highPower = highPower)
            return true
        }
        return false
    }

    @SuppressLint("MissingPermission")
    private fun advertiseManufacturerFrame(mfgData: ByteArray, highPower: Boolean) {
        val adapter = bluetoothAdapter ?: return
        if (!adapter.isEnabled) return
        val advertiser: BluetoothLeAdvertiser = adapter.bluetoothLeAdvertiser ?: return

        stopAdvertising()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && isExtendedAdvertisingSupported) {
            val params = AdvertisingSetParameters.Builder()
                .setLegacyMode(mfgData.size <= 24)
                .setConnectable(true)
                .setScannable(mfgData.size <= 24)
                .setInterval(
                    if (highPower) AdvertisingSetParameters.INTERVAL_LOW
                    else AdvertisingSetParameters.INTERVAL_MEDIUM
                )
                .setTxPowerLevel(
                    if (highPower) AdvertisingSetParameters.TX_POWER_HIGH
                    else AdvertisingSetParameters.TX_POWER_MEDIUM
                )
                .build()

            val data = AdvertiseData.Builder()
                .setIncludeDeviceName(false)
                .addServiceUuid(ParcelUuid(MeshConstants.SERVICE_UUID))
                .addManufacturerData(MeshConstants.MANUFACTURER_ID, mfgData)
                .build()

            val cb = object : AdvertisingSetCallback() {
                override fun onAdvertisingSetStarted(
                    advertisingSet: AdvertisingSet?,
                    txPower: Int,
                    status: Int
                ) {
                    if (status == ADVERTISE_SUCCESS) {
                        activeAdvertisingSet = advertisingSet
                    }
                }
            }
            activeAdvSetCallback = cb
            runCatching {
                advertiser.startAdvertisingSet(params, data, null, null, null, cb)
            }
        } else {
            val trimmed = if (mfgData.size > 20) mfgData.copyOf(20) else mfgData
            val settings = AdvertiseSettings.Builder()
                .setAdvertiseMode(
                    if (highPower) AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY
                    else AdvertiseSettings.ADVERTISE_MODE_BALANCED
                )
                .setTxPowerLevel(
                    if (highPower) AdvertiseSettings.ADVERTISE_TX_POWER_HIGH
                    else AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM
                )
                .setConnectable(true)
                .build()

            val data = AdvertiseData.Builder()
                .setIncludeDeviceName(false)
                .addServiceUuid(ParcelUuid(MeshConstants.SERVICE_UUID))
                .addManufacturerData(MeshConstants.MANUFACTURER_ID, trimmed)
                .build()

            runCatching { advertiser.startAdvertising(settings, data, legacyAdvertiseCallback) }
        }
    }

    @SuppressLint("MissingPermission")
    fun stopAdvertising() {
        val advertiser = bluetoothAdapter?.bluetoothLeAdvertiser ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            activeAdvSetCallback?.let { cb ->
                runCatching { advertiser.stopAdvertisingSet(cb) }
            }
            activeAdvSetCallback = null
            activeAdvertisingSet = null
        }
        runCatching { advertiser.stopAdvertising(legacyAdvertiseCallback) }
    }

    @SuppressLint("MissingPermission")
    private fun startScanWindow() {
        if (isScanning) return
        val scanner: BluetoothLeScanner = bluetoothAdapter?.bluetoothLeScanner ?: return
        val filter = ScanFilter.Builder()
            .setServiceUuid(ParcelUuid(MeshConstants.SERVICE_UUID))
            .build()
        val settingsBuilder = ScanSettings.Builder()
            .setScanMode(
                when (currentPowerMode) {
                    PowerMode.PERFORMANCE -> ScanSettings.SCAN_MODE_LOW_LATENCY
                    PowerMode.BALANCED -> ScanSettings.SCAN_MODE_BALANCED
                    PowerMode.SURVIVAL -> ScanSettings.SCAN_MODE_LOW_POWER
                }
            )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            settingsBuilder.setLegacy(false)
            settingsBuilder.setPhy(ScanSettings.PHY_LE_ALL_SUPPORTED)
        }
        runCatching {
            scanner.startScan(listOf(filter), settingsBuilder.build(), scanCallback)
            isScanning = true
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopScanWindow() {
        if (!isScanning) return
        val scanner = bluetoothAdapter?.bluetoothLeScanner
        runCatching { scanner?.stopScan(scanCallback) }
        isScanning = false
    }
}
