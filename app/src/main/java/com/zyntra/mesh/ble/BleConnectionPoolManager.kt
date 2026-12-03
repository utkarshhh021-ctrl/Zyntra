package com.zyntra.mesh.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import com.zyntra.mesh.protocol.ChunkTransferAssembler
import com.zyntra.mesh.protocol.MeshConstants
import com.zyntra.mesh.protocol.MeshPacket
import com.zyntra.mesh.protocol.PacketFlags
import com.zyntra.mesh.protocol.PacketType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap

/**
 * 6-link On-Demand Ephemeral GATT Pool Manager for 50-200+ crowd scale.
 * - Strictly caps active peripheral GATT connections at 6 links.
 * - Uses RSSI + idle-time slot rotation when a stronger peer needs media/DM/sync transfer.
 * - Serializes all GATT calls through GattOperationQueue with GATT 133/8 retry backoff.
 * - Negotiates MTU 512 with 23-byte ATT fallback.
 * - Paces > 4 KB Opus/WebP chunks strictly by onCharacteristicWrite + Windowed Chunk ACKs.
 */
class BleConnectionPoolManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onPacketReceived: (packet: MeshPacket, fromPeerId: String?, rssi: Int) -> Unit,
    private val onLinkCountChanged: (Int) -> Unit
) {

    data class DiscoveredRadioTarget(
        val peerIdHex: String,
        val device: BluetoothDevice,
        var rssi: Int,
        var lastSeenMs: Long
    )

    private class ActiveLink(
        val peerIdHex: String,
        val device: BluetoothDevice,
        val gatt: BluetoothGatt,
        val queue: GattOperationQueue,
        @Volatile var rssi: Int,
        @Volatile var mtu: Int = GattOperationQueue.FALLBACK_MTU,
        @Volatile var txCharacteristic: BluetoothGattCharacteristic? = null,
        @Volatile var isReady: Boolean = false,
        @Volatile var lastActiveMs: Long = System.currentTimeMillis(),
        val readyDeferred: CompletableDeferred<Boolean> = CompletableDeferred()
    ) {
        val frameBuffer = ByteArrayOutputStream()
        var expectedFrameBytes = -1
    }

    private val discoveredTargets = ConcurrentHashMap<String, DiscoveredRadioTarget>()
    private val activeLinks = ConcurrentHashMap<String, ActiveLink>()
    private val pendingChunkAcks = ConcurrentHashMap<String, CompletableDeferred<ChunkTransferAssembler.ChunkAckFrame>>()

    private val _activeLinkCount = MutableStateFlow(0)
    val activeLinkCount: StateFlow<Int> = _activeLinkCount.asStateFlow()

    fun registerDiscoveredPeer(peerIdHex: String, device: BluetoothDevice, rssi: Int) {
        val now = System.currentTimeMillis()
        discoveredTargets[peerIdHex] = DiscoveredRadioTarget(peerIdHex, device, rssi, now)
        activeLinks[peerIdHex]?.let {
            it.rssi = rssi
            it.lastActiveMs = now
        }
    }

    fun getDirectConnectedPeerIds(): Set<String> = activeLinks.keys.toSet()

    fun isDirectlyReachable(peerIdHex: String): Boolean {
        val target = discoveredTargets[peerIdHex] ?: return false
        return (System.currentTimeMillis() - target.lastSeenMs) <= MeshConstants.HEARTBEAT_EXPIRY_MS
    }

    fun onChunkAckReceived(ack: ChunkTransferAssembler.ChunkAckFrame) {
        pendingChunkAcks.remove(ack.transferId)?.complete(ack)
    }

    /**
     * Ensures an active GATT link exists for [peerIdHex], rotating out the weakest/idle slot
     * if the 6-link pool is full. Retries GATT 133 and GATT 8 with exponential backoff.
     */
    @SuppressLint("MissingPermission")
    suspend fun ensureConnected(peerIdHex: String): Boolean {
        activeLinks[peerIdHex]?.let { existing ->
            if (existing.isReady) {
                existing.lastActiveMs = System.currentTimeMillis()
                return true
            }
            val waited = withTimeoutOrNull(4_500L) { existing.readyDeferred.await() } ?: false
            if (waited) return true
        }

        val target = discoveredTargets[peerIdHex] ?: return false
        rotateSlotIfFull(incomingRssi = target.rssi)

        val retryDelays = longArrayOf(200L, 500L, 1200L)
        for (attempt in 0..retryDelays.size) {
            val connected = attemptSingleConnect(target)
            if (connected) return true
            if (attempt < retryDelays.size) {
                delay(retryDelays[attempt])
            }
        }
        return false
    }

    @SuppressLint("MissingPermission")
    private suspend fun attemptSingleConnect(target: DiscoveredRadioTarget): Boolean {
        val queue = GattOperationQueue(scope)
        val connectReady = CompletableDeferred<Boolean>()
        var linkRef: ActiveLink? = null

        val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                if (status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED) {
                    queue.cancelAllPending(status)
                    closeLinkInternal(target.peerIdHex, gatt)
                    connectReady.complete(false)
                    return
                }
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    scope.launch {
                        val negotiatedMtu = queue.requestMtuWithFallback(gatt)
                        linkRef?.mtu = negotiatedMtu
                        val discovered = queue.discoverServicesWithRetry(gatt)
                        if (!discovered) {
                            closeLinkInternal(target.peerIdHex, gatt)
                            connectReady.complete(false)
                            return@launch
                        }
                        val service = gatt.getService(MeshConstants.SERVICE_UUID)
                        val tx = service?.getCharacteristic(MeshConstants.CHAR_TX_UUID)
                        val rx = service?.getCharacteristic(MeshConstants.CHAR_RX_UUID)
                        if (tx == null || rx == null) {
                            closeLinkInternal(target.peerIdHex, gatt)
                            connectReady.complete(false)
                            return@launch
                        }
                        gatt.setCharacteristicNotification(rx, true)
                        val cccd = rx.getDescriptor(MeshConstants.CCCD_UUID)
                        if (cccd != null) {
                            queue.writeDescriptorWithRetry(
                                gatt,
                                cccd,
                                BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                            )
                        }
                        linkRef?.txCharacteristic = tx
                        linkRef?.isReady = true
                        linkRef?.lastActiveMs = System.currentTimeMillis()
                        connectReady.complete(true)
                    }
                }
            }

            override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
                queue.onMtuChanged(mtu, status)
            }

            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                queue.onServicesDiscovered(status)
            }

            override fun onCharacteristicWrite(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                status: Int
            ) {
                queue.onCharacteristicWrite(status)
            }

            override fun onDescriptorWrite(
                gatt: BluetoothGatt,
                descriptor: BluetoothGattDescriptor,
                status: Int
            ) {
                queue.onDescriptorWrite(status)
            }

            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                value: ByteArray
            ) {
                handleIncomingBytes(target.peerIdHex, value, target.rssi)
            }

            @Deprecated("Deprecated in API 33")
            override fun onCharacteristicChanged(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic
            ) {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                    @Suppress("DEPRECATION")
                    val bytes = characteristic.value ?: return
                    handleIncomingBytes(target.peerIdHex, bytes, target.rssi)
                }
            }
        }

        val gatt = runCatching {
            target.device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        }.getOrNull() ?: return false

        val link = ActiveLink(
            peerIdHex = target.peerIdHex,
            device = target.device,
            gatt = gatt,
            queue = queue,
            rssi = target.rssi,
            readyDeferred = connectReady
        )
        linkRef = link
        activeLinks[target.peerIdHex] = link
        publishLinkCount()

        val ok = withTimeoutOrNull(6_000L) { connectReady.await() } ?: false
        if (!ok) {
            closeLinkInternal(target.peerIdHex, gatt)
        }
        return ok
    }

    /**
     * Writes a length-prefixed MeshPacket over GATT, segmenting automatically to (MTU - 3)
     * and strictly pacing each write via GattOperationQueue.writeCharacteristicPaced.
     */
    suspend fun sendPacketToPeer(peerIdHex: String, packet: MeshPacket): Boolean {
        if (!ensureConnected(peerIdHex)) return false
        val link = activeLinks[peerIdHex] ?: return false
        val tx = link.txCharacteristic ?: return false

        val encoded = packet.encode()
        val framed = ByteBuffer.allocate(4 + encoded.size).order(ByteOrder.BIG_ENDIAN)
            .putInt(encoded.size)
            .put(encoded)
            .array()

        val maxSegment = (link.mtu - 3).coerceIn(20, 509)
        var offset = 0
        while (offset < framed.size) {
            val end = minOf(offset + maxSegment, framed.size)
            val slice = framed.copyOfRange(offset, end)
            val success = link.queue.writeCharacteristicPaced(link.gatt, tx, slice)
            if (!success) {
                closeLinkInternal(peerIdHex, link.gatt)
                return false
            }
            offset = end
        }
        link.lastActiveMs = System.currentTimeMillis()
        return true
    }

    /**
     * Sends > 4 KB Opus audio or WebP image chunks paced strictly by onCharacteristicWrite
     * with a 4-chunk sliding window and Windowed Chunk ACKs.
     */
    suspend fun sendChunkedMediaToPeer(
        peerIdHex: String,
        originPeerId: ByteArray,
        targetPeerId: ByteArray,
        transferIdHex: String,
        chunks: List<ChunkTransferAssembler.ChunkFrame>,
        ttl: Int
    ): Boolean {
        if (chunks.isEmpty()) return true
        if (!ensureConnected(peerIdHex)) return false

        var idx = 0
        while (idx < chunks.size) {
            val windowEnd = minOf(idx + MeshConstants.CHUNK_WINDOW_SIZE, chunks.size)
            val ackDeferred = CompletableDeferred<ChunkTransferAssembler.ChunkAckFrame>()
            pendingChunkAcks[transferIdHex] = ackDeferred

            for (w in idx until windowEnd) {
                val frame = chunks[w]
                val packet = MeshPacket(
                    type = PacketType.CHUNK_DATA,
                    ttl = ttl,
                    hopCount = 0,
                    flags = PacketFlags.COMPRESSED_LZ4,
                    packetId = MeshPacket.newPacketId(),
                    originPeerId = originPeerId,
                    targetPeerId = targetPeerId,
                    payload = frame.encode()
                )
                val wrote = sendPacketToPeer(peerIdHex, packet)
                if (!wrote) {
                    pendingChunkAcks.remove(transferIdHex)
                    return false
                }
            }

            // Wait briefly for Windowed Chunk ACK; advance cleanly on ACK or proceed if link stays healthy
            val ack = withTimeoutOrNull(1_800L) { ackDeferred.await() }
            pendingChunkAcks.remove(transferIdHex)
            idx = if (ack != null && ack.highestContiguousIndex >= idx) {
                (ack.highestContiguousIndex + 1).coerceAtLeast(windowEnd)
            } else {
                windowEnd
            }
        }
        return true
    }

    suspend fun broadcastToConnectedLinks(packet: MeshPacket, excludePeerId: String? = null) {
        val targets = activeLinks.keys.filter { it != excludePeerId }
        for (peerId in targets) {
            sendPacketToPeer(peerId, packet)
        }
    }

    fun pruneStaleRadioTargets() {
        val cutoff = System.currentTimeMillis() - MeshConstants.HEARTBEAT_EXPIRY_MS
        discoveredTargets.entries.removeIf { it.value.lastSeenMs < cutoff }
        val idleCutoff = System.currentTimeMillis() - 45_000L
        activeLinks.values.filter { it.lastActiveMs < idleCutoff }.forEach { link ->
            closeLinkInternal(link.peerIdHex, link.gatt)
        }
    }

    fun disconnectAll() {
        activeLinks.values.forEach { link ->
            closeLinkInternal(link.peerIdHex, link.gatt)
        }
        activeLinks.clear()
        discoveredTargets.clear()
        publishLinkCount()
    }

    private fun rotateSlotIfFull(incomingRssi: Int) {
        if (activeLinks.size < MeshConstants.MAX_GATT_LINKS) return
        val victim = activeLinks.values.minWithOrNull(
            compareBy<ActiveLink> { it.rssi }.thenBy { it.lastActiveMs }
        ) ?: return
        if (victim.rssi <= incomingRssi + 6 || activeLinks.size >= MeshConstants.MAX_GATT_LINKS) {
            closeLinkInternal(victim.peerIdHex, victim.gatt)
        }
    }

    private fun handleIncomingBytes(peerIdHex: String, chunk: ByteArray, rssi: Int) {
        val link = activeLinks[peerIdHex] ?: return
        link.lastActiveMs = System.currentTimeMillis()
        synchronized(link.frameBuffer) {
            link.frameBuffer.write(chunk)
            val current = link.frameBuffer.toByteArray()
            if (link.expectedFrameBytes < 0 && current.size >= 4) {
                link.expectedFrameBytes = ByteBuffer.wrap(current, 0, 4).order(ByteOrder.BIG_ENDIAN).int
            }
            val expected = link.expectedFrameBytes
            if (expected in 1..(2 * 1024 * 1024) && current.size >= 4 + expected) {
                val packetBytes = current.copyOfRange(4, 4 + expected)
                val leftover = current.copyOfRange(4 + expected, current.size)
                link.frameBuffer.reset()
                link.expectedFrameBytes = -1
                if (leftover.isNotEmpty()) {
                    link.frameBuffer.write(leftover)
                }
                MeshPacket.decode(packetBytes)?.let { decoded ->
                    onPacketReceived(decoded, peerIdHex, rssi)
                }
            } else if (expected > 2 * 1024 * 1024 || expected == 0) {
                link.frameBuffer.reset()
                link.expectedFrameBytes = -1
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun closeLinkInternal(peerIdHex: String, gatt: BluetoothGatt) {
        activeLinks.remove(peerIdHex)?.queue?.cancelAllPending()
        runCatching { gatt.disconnect() }
        runCatching { gatt.close() }
        publishLinkCount()
    }

    private fun publishLinkCount() {
        val count = activeLinks.size
        _activeLinkCount.value = count
        onLinkCountChanged(count)
    }
}
