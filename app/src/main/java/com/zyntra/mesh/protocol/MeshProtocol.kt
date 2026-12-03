package com.zyntra.mesh.protocol

import com.zyntra.mesh.crypto.Lz4Codec
import com.zyntra.mesh.crypto.hexToByteArray
import com.zyntra.mesh.crypto.toHexString
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

object MeshConstants {
    val SERVICE_UUID: UUID = UUID.fromString("0000FD5A-0000-1000-8000-00805F9B34FB")
    val CHAR_TX_UUID: UUID = UUID.fromString("5A594E54-5241-4D45-5348-000000000001")
    val CHAR_RX_UUID: UUID = UUID.fromString("5A594E54-5241-4D45-5348-000000000002")
    val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805F9B34FB")

    const val MANUFACTURER_ID = 0x5A59 // "ZY"
    const val PROTOCOL_VERSION: Byte = 1

    const val DEFAULT_TTL = 7
    const val CONGESTED_TTL = 5
    const val MAX_GATT_LINKS = 6
    const val HEARTBEAT_EXPIRY_MS = 30_000L
    const val SEEN_CACHE_CAPACITY = 1_000
    const val SEEN_CACHE_TTL_MS = 300_000L // 5 minutes
    const val TOPOLOGY_NEIGHBOR_CAP = 10
    const val TOPOLOGY_TTL_MS = 60_000L

    const val NORMAL_BURST_COUNT = 3
    const val SOS_BURST_COUNT = 5
    const val BURST_SPACING_MS = 300L

    const val CHUNK_PAYLOAD_BYTES = 469
    const val CHUNK_WINDOW_SIZE = 4
    const val MAX_COURIER_PAYLOAD_BYTES = 16 * 1024
    const val MAX_IMAGE_BYTES = 1024 * 1024 // 1 MiB
    const val GOSSIP_INTERVAL_MS = 15_000L

    val BROADCAST_PEER_ID = ByteArray(8) { 0xFF.toByte() }
}

enum class PacketType(val code: Byte) {
    ANNOUNCE(0x01),
    PUBLIC_CHAT(0x02),
    ROOM_CHAT(0x03),
    DIRECT_XX_HANDSHAKE(0x04),
    DIRECT_XX_DATA(0x05),
    DIRECT_X_SEALED(0x06),
    SOS_BEACON(0x07),
    DELIVERY_ACK(0x08),
    READ_ACK(0x09),
    CHUNK_DATA(0x0A),
    CHUNK_ACK(0x0B),
    GOSSIP_INVENTORY(0x0C),
    GOSSIP_REQUEST(0x0D),
    TOPOLOGY_PROBE(0x0E);

    companion object {
        fun fromCode(code: Byte): PacketType? = entries.firstOrNull { it.code == code }
    }
}

object PacketFlags {
    const val NONE: Byte = 0x00
    const val COMPRESSED_LZ4: Byte = 0x01
    const val PRIORITY_SOS: Byte = 0x02
    const val SOURCE_ROUTED: Byte = 0x04
    const val STEALTH_SEALED: Byte = 0x08
}

data class MeshPacket(
    val type: PacketType,
    val ttl: Int,
    val hopCount: Int,
    val flags: Byte,
    val packetId: ByteArray,      // 8 bytes
    val originPeerId: ByteArray,  // 8 bytes
    val targetPeerId: ByteArray,  // 8 bytes (0xFF..FF for broadcast)
    val routePath: List<ByteArray> = emptyList(),
    val payload: ByteArray
) {
    val packetIdHex: String get() = packetId.toHexString()
    val originPeerIdHex: String get() = originPeerId.toHexString()
    val targetPeerIdHex: String get() = targetPeerId.toHexString()
    val isBroadcast: Boolean get() = targetPeerId.all { it == 0xFF.toByte() }

    fun encode(): ByteArray {
        val routeCount = minOf(routePath.size, 7)
        val totalSize = 1 + 1 + 1 + 1 + 1 + 8 + 8 + 8 + 1 + (routeCount * 8) + 4 + payload.size
        val buf = ByteBuffer.allocate(totalSize).order(ByteOrder.BIG_ENDIAN)
        buf.put(MeshConstants.PROTOCOL_VERSION)
        buf.put(type.code)
        buf.put(ttl.coerceIn(0, 15).toByte())
        buf.put(hopCount.coerceIn(0, 15).toByte())
        buf.put(flags)
        buf.put(packetId, 0, 8)
        buf.put(originPeerId, 0, 8)
        buf.put(targetPeerId, 0, 8)
        buf.put(routeCount.toByte())
        for (i in 0 until routeCount) {
            buf.put(routePath[i], 0, 8)
        }
        buf.putInt(payload.size)
        buf.put(payload)
        return buf.array()
    }

    fun nextHopCopy(newTtl: Int, remainingRoute: List<ByteArray> = routePath): MeshPacket {
        return copy(
            ttl = newTtl,
            hopCount = hopCount + 1,
            routePath = remainingRoute
        )
    }

    companion object {
        private val random = SecureRandom()

        fun newPacketId(): ByteArray = ByteArray(8).also { random.nextBytes(it) }

        fun decode(bytes: ByteArray): MeshPacket? {
            if (bytes.size < 34) return null
            return try {
                val buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
                val version = buf.get()
                if (version != MeshConstants.PROTOCOL_VERSION) return null
                val type = PacketType.fromCode(buf.get()) ?: return null
                val ttl = buf.get().toInt() and 0xFF
                val hopCount = buf.get().toInt() and 0xFF
                val flags = buf.get()
                val packetId = ByteArray(8).also { buf.get(it) }
                val originId = ByteArray(8).also { buf.get(it) }
                val targetId = ByteArray(8).also { buf.get(it) }
                val routeCount = buf.get().toInt() and 0xFF
                if (routeCount > 7 || buf.remaining() < routeCount * 8 + 4) return null
                val route = List(routeCount) { ByteArray(8).also { buf.get(it) } }
                val payloadLen = buf.int
                if (payloadLen < 0 || payloadLen > buf.remaining()) return null
                val payload = ByteArray(payloadLen).also { buf.get(it) }
                MeshPacket(
                    type = type,
                    ttl = ttl,
                    hopCount = hopCount,
                    flags = flags,
                    packetId = packetId,
                    originPeerId = originId,
                    targetPeerId = targetId,
                    routePath = route,
                    payload = payload
                )
            } catch (_: Exception) {
                null
            }
        }
    }
}

/**
 * Compact wire format for connectionless BLE Advertising frames (Bluetooth 5.0 AE & Legacy fallback).
 * Frame type byte:
 *   0x01 = Compact Heartbeat Beacon (8B peerId + 1B battery + 1B flags + callsign <= 12B)
 *   0x02 = Extended Mesh Packet (full MeshPacket encoded, up to ~220 bytes over BT 5.0 AE)
 */
object AdvFrameCodec {
    const val FRAME_BEACON: Byte = 0x01
    const val FRAME_EXTENDED_PACKET: Byte = 0x02

    data class CompactBeacon(
        val peerIdHex: String,
        val batteryPct: Int,
        val isRescueMode: Boolean,
        val callsign: String
    )

    fun encodeCompactBeacon(
        peerIdBytes: ByteArray,
        batteryPct: Int,
        isRescueMode: Boolean,
        callsign: String
    ): ByteArray {
        val nameBytes = callsign.toByteArray(Charsets.UTF_8).take(10).toByteArray()
        val buf = ByteBuffer.allocate(1 + 8 + 1 + 1 + nameBytes.size)
        buf.put(FRAME_BEACON)
        buf.put(peerIdBytes, 0, 8)
        buf.put(batteryPct.coerceIn(0, 100).toByte())
        buf.put(if (isRescueMode) 1.toByte() else 0.toByte())
        buf.put(nameBytes)
        return buf.array()
    }

    fun decodeCompactBeacon(data: ByteArray): CompactBeacon? {
        if (data.size < 11 || data[0] != FRAME_BEACON) return null
        val peerId = data.copyOfRange(1, 9).toHexString()
        val battery = data[9].toInt() and 0xFF
        val rescue = data[10].toInt() != 0
        val callsign = if (data.size > 11) {
            String(data, 11, data.size - 11, Charsets.UTF_8).trim().ifBlank { "Node-${peerId.take(4).uppercase()}" }
        } else {
            "Node-${peerId.take(4).uppercase()}"
        }
        return CompactBeacon(peerId, battery, rescue, callsign)
    }

    fun encodeExtendedPacket(packet: MeshPacket): ByteArray {
        val raw = packet.encode()
        return ByteArray(1 + raw.size).apply {
            this[0] = FRAME_EXTENDED_PACKET
            System.arraycopy(raw, 0, this, 1, raw.size)
        }
    }

    fun decodeExtendedPacket(data: ByteArray): MeshPacket? {
        if (data.size < 35 || data[0] != FRAME_EXTENDED_PACKET) return null
        return MeshPacket.decode(data.copyOfRange(1, data.size))
    }
}

/**
 * Splits > 4 KB Opus audio or WebP images into LZ4-compressed ~469-byte chunks and
 * reassembles them with windowed chunk acknowledgement tracking.
 */
class ChunkTransferAssembler {

    data class ChunkFrame(
        val transferId: String,
        val chunkIndex: Int,
        val totalChunks: Int,
        val mediaTypeCode: Byte,
        val data: ByteArray
    ) {
        fun encode(): ByteArray {
            val idBytes = transferId.hexToByteArray().copyOf(8)
            val buf = ByteBuffer.allocate(8 + 2 + 2 + 1 + data.size).order(ByteOrder.BIG_ENDIAN)
            buf.put(idBytes)
            buf.putShort(chunkIndex.toShort())
            buf.putShort(totalChunks.toShort())
            buf.put(mediaTypeCode)
            buf.put(data)
            return buf.array()
        }

        companion object {
            fun decode(bytes: ByteArray): ChunkFrame? {
                if (bytes.size < 13) return null
                val buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
                val idBytes = ByteArray(8).also { buf.get(it) }
                val idx = buf.short.toInt() and 0xFFFF
                val total = buf.short.toInt() and 0xFFFF
                val mediaCode = buf.get()
                val data = ByteArray(buf.remaining()).also { buf.get(it) }
                if (total <= 0 || idx >= total) return null
                return ChunkFrame(idBytes.toHexString(), idx, total, mediaCode, data)
            }
        }
    }

    data class ChunkAckFrame(
        val transferId: String,
        val highestContiguousIndex: Int,
        val receivedMask: Int
    ) {
        fun encode(): ByteArray {
            val idBytes = transferId.hexToByteArray().copyOf(8)
            val buf = ByteBuffer.allocate(8 + 2 + 4).order(ByteOrder.BIG_ENDIAN)
            buf.put(idBytes)
            buf.putShort(highestContiguousIndex.toShort())
            buf.putInt(receivedMask)
            return buf.array()
        }

        companion object {
            fun decode(bytes: ByteArray): ChunkAckFrame? {
                if (bytes.size < 14) return null
                val buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
                val idBytes = ByteArray(8).also { buf.get(it) }
                val highest = buf.short.toInt() and 0xFFFF
                val mask = buf.int
                return ChunkAckFrame(idBytes.toHexString(), highest, mask)
            }
        }
    }

    private class IncomingTransfer(
        val totalChunks: Int,
        val mediaTypeCode: Byte,
        val createdAtMs: Long = System.currentTimeMillis()
    ) {
        val chunks = ConcurrentHashMap<Int, ByteArray>()

        fun highestContiguous(): Int {
            var i = 0
            while (chunks.containsKey(i)) i++
            return i - 1
        }

        fun windowMask(base: Int): Int {
            var mask = 0
            for (bit in 0 until 32) {
                if (chunks.containsKey(base + 1 + bit)) {
                    mask = mask or (1 shl bit)
                }
            }
            return mask
        }
    }

    private val incoming = ConcurrentHashMap<String, IncomingTransfer>()

    fun splitIntoCompressedChunks(
        transferIdHex: String,
        mediaTypeCode: Byte,
        rawPayload: ByteArray
    ): List<ChunkFrame> {
        val compressed = Lz4Codec.compress(rawPayload)
        val chunkSize = MeshConstants.CHUNK_PAYLOAD_BYTES
        val total = ((compressed.size + chunkSize - 1) / chunkSize).coerceAtLeast(1)
        val frames = ArrayList<ChunkFrame>(total)
        for (i in 0 until total) {
            val start = i * chunkSize
            val end = minOf(start + chunkSize, compressed.size)
            frames.add(
                ChunkFrame(
                    transferId = transferIdHex,
                    chunkIndex = i,
                    totalChunks = total,
                    mediaTypeCode = mediaTypeCode,
                    data = compressed.copyOfRange(start, end)
                )
            )
        }
        return frames
    }

    data class AssemblyResult(
        val ackFrame: ChunkAckFrame,
        val completedBytes: ByteArray?,
        val mediaTypeCode: Byte
    )

    fun acceptChunk(frame: ChunkFrame): AssemblyResult {
        pruneStaleTransfers()
        val transfer = incoming.computeIfAbsent(frame.transferId) {
            IncomingTransfer(frame.totalChunks, frame.mediaTypeCode)
        }
        transfer.chunks[frame.chunkIndex] = frame.data
        val highest = transfer.highestContiguous()
        val ack = ChunkAckFrame(
            transferId = frame.transferId,
            highestContiguousIndex = highest.coerceAtLeast(0),
            receivedMask = transfer.windowMask(highest)
        )

        if (transfer.chunks.size >= transfer.totalChunks) {
            val out = ByteArrayOutputStream()
            var complete = true
            for (i in 0 until transfer.totalChunks) {
                val piece = transfer.chunks[i]
                if (piece == null) {
                    complete = false
                    break
                }
                out.write(piece)
            }
            if (complete) {
                incoming.remove(frame.transferId)
                val decompressed = runCatching { Lz4Codec.decompress(out.toByteArray()) }.getOrNull()
                return AssemblyResult(ack, decompressed, transfer.mediaTypeCode)
            }
        }
        return AssemblyResult(ack, null, frame.mediaTypeCode)
    }

    private fun pruneStaleTransfers() {
        val cutoff = System.currentTimeMillis() - 120_000L
        incoming.entries.removeIf { it.value.createdAtMs < cutoff }
    }
}
