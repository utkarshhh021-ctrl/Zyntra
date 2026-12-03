package com.zyntra.mesh.ble

import android.content.Context
import com.zyntra.mesh.crypto.IdentityManager
import com.zyntra.mesh.crypto.Lz4Codec
import com.zyntra.mesh.crypto.NoiseProtocol
import com.zyntra.mesh.crypto.X25519
import com.zyntra.mesh.crypto.hexToByteArray
import com.zyntra.mesh.crypto.toHexString
import com.zyntra.mesh.data.ChannelType
import com.zyntra.mesh.data.CourierEntity
import com.zyntra.mesh.data.CryptoMode
import com.zyntra.mesh.data.DeliveryStatus
import com.zyntra.mesh.data.GossipCacheEntity
import com.zyntra.mesh.data.MediaType
import com.zyntra.mesh.data.MeshDao
import com.zyntra.mesh.data.MessageEntity
import com.zyntra.mesh.data.OutboxEntity
import com.zyntra.mesh.data.PeerEntity
import com.zyntra.mesh.data.RoomEntity
import com.zyntra.mesh.data.StorageJanitor
import com.zyntra.mesh.data.UserSettings
import com.zyntra.mesh.protocol.ChunkTransferAssembler
import com.zyntra.mesh.protocol.MeshConstants
import com.zyntra.mesh.protocol.MeshPacket
import com.zyntra.mesh.protocol.PacketFlags
import com.zyntra.mesh.protocol.PacketType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.LinkedHashMap
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.random.Random

data class DeliveryMetrics(
    val meshRunning: Boolean = false,
    val bluetoothEnabled: Boolean = false,
    val extendedAdvSupported: Boolean = false,
    val activeGattLinks: Int = 0,
    val effectiveTtl: Int = MeshConstants.DEFAULT_TTL,
    val packetsSent: Long = 0L,
    val packetsReceived: Long = 0L,
    val packetsRelayed: Long = 0L,
    val packetsDroppedDuplicate: Long = 0L,
    val signedDeliveryAcks: Long = 0L,
    val signedReadAcks: Long = 0L,
    val avgAckLatencyMs: Long = 0L,
    val topologyKnownNodes: Int = 0
)

/**
 * Core BLE Mesh Router running exclusively on a dedicated SingleThreadDispatcher to guarantee zero UI lag.
 * Implements:
 * - Controlled Flooding (TTL=7, clamped to 5 when GATT links >= 6) + Split Horizon + 10-220ms jitter
 * - LRU Seen-Set (1,000 entries / 5-minute expiry)
 * - 60s Shallow Topology Map (10 neighbors) for Source Routing with flood fallback
 * - 30-second Heartbeat Expiry (zero ghost peers)
 * - Noise XX (direct) & Noise X Sealed Sender (multi-hop 7-hop chain) + True Signed ACKs
 * - 3x Rapid Relay Burst (5x for SOS) + Bounded Outbox / Spray-and-Wait Couriers / 15s Gossip Sync
 */
class MeshRouter(
    private val context: Context,
    private val dao: MeshDao,
    private val identityManager: IdentityManager,
    private val janitor: StorageJanitor,
    private val onAcquireRelayWakeLock: () -> Unit,
    private val onSosAlertReceived: (senderName: String, message: String) -> Unit
) {

    val singleThreadDispatcher = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "zyntra-mesh-worker").apply { isDaemon = true }
    }.asCoroutineDispatcher()

    val meshScope = CoroutineScope(singleThreadDispatcher)

    private val _metrics = MutableStateFlow(DeliveryMetrics())
    val metrics: StateFlow<DeliveryMetrics> = _metrics.asStateFlow()

    @Volatile
    private var currentSettings: UserSettings = UserSettings()

    @Volatile
    private var localBatteryPct: Int = 100

    private var transmitPacketFn: (suspend (MeshPacket, String?, Boolean) -> Unit)? = null
    private var sendMediaChunksFn: (suspend (String, ByteArray, ByteArray, String, List<ChunkTransferAssembler.ChunkFrame>, Int) -> Boolean)? = null
    private var isDirectPeerFn: ((String) -> Boolean)? = null

    private val chunkAssembler = ChunkTransferAssembler()
    private val noiseSessions = ConcurrentHashMap<String, NoiseProtocol.NoiseXXSession>()
    private val pendingAckTimestamps = ConcurrentHashMap<String, Long>()
    private val transferMetadata = ConcurrentHashMap<String, JSONObject>()

    // LRU Seen-Set: capacity 1,000, expiry 5 minutes
    private val seenCache = object : LinkedHashMap<String, Long>(MeshConstants.SEEN_CACHE_CAPACITY + 16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean {
            return size > MeshConstants.SEEN_CACHE_CAPACITY
        }
    }

    // 60s Shallow Topology Map (up to 10 neighbors -> their neighbor peer IDs)
    private data class NeighborTopology(val neighbors: Set<String>, val updatedAtMs: Long)
    private val topologyMap = ConcurrentHashMap<String, NeighborTopology>()

    fun attachTransport(
        transmitPacket: suspend (packet: MeshPacket, excludePeerId: String?, highPriority: Boolean) -> Unit,
        sendMediaChunks: suspend (
            peerIdHex: String,
            originPeerId: ByteArray,
            targetPeerId: ByteArray,
            transferIdHex: String,
            chunks: List<ChunkTransferAssembler.ChunkFrame>,
            ttl: Int
        ) -> Boolean,
        isDirectPeer: (String) -> Boolean
    ) {
        transmitPacketFn = transmitPacket
        sendMediaChunksFn = sendMediaChunks
        isDirectPeerFn = isDirectPeer
    }

    fun updateSettings(settings: UserSettings) {
        currentSettings = settings
    }

    fun updateBattery(pct: Int) {
        localBatteryPct = pct.coerceIn(0, 100)
    }

    fun updateRadioState(running: Boolean, btEnabled: Boolean, extendedAdv: Boolean, activeLinks: Int) {
        val effectiveTtl = if (activeLinks >= MeshConstants.MAX_GATT_LINKS) {
            MeshConstants.CONGESTED_TTL
        } else {
            MeshConstants.DEFAULT_TTL
        }
        _metrics.update {
            it.copy(
                meshRunning = running,
                bluetoothEnabled = btEnabled,
                extendedAdvSupported = extendedAdv,
                activeGattLinks = activeLinks,
                effectiveTtl = effectiveTtl,
                topologyKnownNodes = topologyMap.size
            )
        }
    }

    fun startMaintenanceLoops() {
        // 30-Second Heartbeat Expiry reaper (zero ghost peers)
        meshScope.launch {
            while (isActive) {
                delay(5_000L)
                val cutoff = System.currentTimeMillis() - MeshConstants.HEARTBEAT_EXPIRY_MS
                dao.expireStalePeers(cutoff)
                pruneTopologyMap()
            }
        }

        // 15-Second Gossip Sync + Outbox & Courier flush
        meshScope.launch {
            while (isActive) {
                delay(MeshConstants.GOSSIP_INTERVAL_MS)
                runGossipInventoryBroadcast()
                flushPendingOutbox()
                relayActiveCouriers()
            }
        }

        // 60-Second Shallow Topology Probe + StorageJanitor maintenance
        meshScope.launch {
            while (isActive) {
                delay(MeshConstants.TOPOLOGY_TTL_MS)
                broadcastTopologyProbe()
                janitor.runMaintenanceCycle()
            }
        }
    }

    private fun currentEffectiveTtl(): Int {
        return if (_metrics.value.activeGattLinks >= MeshConstants.MAX_GATT_LINKS) {
            MeshConstants.CONGESTED_TTL
        } else {
            MeshConstants.DEFAULT_TTL
        }
    }

    fun onCompactBeaconSeen(peerIdHex: String, callsign: String, batteryPct: Int, rssi: Int) {
        if (peerIdHex == identityManager.current.peerIdHex) return
        meshScope.launch {
            val now = System.currentTimeMillis()
            val existing = dao.getPeerById(peerIdHex)
            dao.upsertPeer(
                PeerEntity(
                    peerId = peerIdHex,
                    displayName = existing?.displayName?.takeIf { existing.isVerifiedQr } ?: callsign,
                    pubKeyHex = existing?.pubKeyHex ?: "",
                    rssi = rssi,
                    hopDistance = 1,
                    isFavorite = existing?.isFavorite ?: false,
                    isVerifiedQr = existing?.isVerifiedQr ?: false,
                    batteryPct = batteryPct,
                    latitude = existing?.latitude,
                    longitude = existing?.longitude,
                    lastSeenMs = now,
                    isOnline = true,
                    isDirectLink = true
                )
            )
        }
    }

    fun buildAnnouncePacket(): MeshPacket {
        val id = identityManager.current
        val now = System.currentTimeMillis()
        val tag = NoiseProtocol.computeAnnounceTag(id.publicKey, id.peerIdBytes, currentSettings.callsign, now)
        val json = JSONObject().apply {
            put("pub", id.publicKeyHex)
            put("name", currentSettings.callsign)
            put("bat", localBatteryPct)
            put("ts", now)
            put("tag", tag.toHexString())
        }.toString().toByteArray(Charsets.UTF_8)

        return MeshPacket(
            type = PacketType.ANNOUNCE,
            ttl = 2,
            hopCount = 0,
            flags = PacketFlags.NONE,
            packetId = MeshPacket.newPacketId(),
            originPeerId = id.peerIdBytes,
            targetPeerId = MeshConstants.BROADCAST_PEER_ID,
            payload = json
        )
    }

    fun onIncomingPacket(packet: MeshPacket, fromPeerId: String?, rssi: Int) {
        meshScope.launch {
            val now = System.currentTimeMillis()
            if (packet.originPeerIdHex == identityManager.current.peerIdHex) return@launch

            // LRU Seen-Set deduplication (1,000 / 5 minutes)
            if (isDuplicatePacket(packet.packetIdHex, now)) {
                _metrics.update { it.copy(packetsDroppedDuplicate = it.packetsDroppedDuplicate + 1) }
                return@launch
            }
            _metrics.update { it.copy(packetsReceived = it.packetsReceived + 1) }

            // Cache gossip packet for 15s gossip sync (bounded 1,000 / 6h)
            if (packet.type in setOf(
                    PacketType.PUBLIC_CHAT,
                    PacketType.ROOM_CHAT,
                    PacketType.DIRECT_X_SEALED,
                    PacketType.SOS_BEACON
                )
            ) {
                val encoded = packet.encode()
                dao.insertGossip(
                    GossipCacheEntity(
                        packetId = packet.packetIdHex,
                        payload = encoded,
                        createdAt = now,
                        expiresAt = now + 21_600_000L
                    )
                )
            }

            // Refresh peer heartbeat for origin if known
            val existingOrigin = dao.getPeerById(packet.originPeerIdHex)
            if (existingOrigin != null) {
                dao.upsertPeer(
                    existingOrigin.copy(
                        rssi = if (packet.hopCount == 0) rssi else existingOrigin.rssi,
                        hopDistance = minOf(existingOrigin.hopDistance, packet.hopCount + 1),
                        lastSeenMs = now,
                        isOnline = true
                    )
                )
            }

            val forUs = packet.isBroadcast || packet.targetPeerIdHex == identityManager.current.peerIdHex
            if (forUs) {
                processPacketLocally(packet, fromPeerId, rssi)
            }

            // Controlled Flooding / Source Routing Relay with Split Horizon + 10-220ms jitter
            val shouldRelay = packet.ttl > 1 && (!forUs || packet.isBroadcast)
            if (shouldRelay && packet.type != PacketType.GOSSIP_INVENTORY && packet.type != PacketType.TOPOLOGY_PROBE) {
                relayWithJitter(packet, excludePeerId = fromPeerId)
            }
        }
    }

    private suspend fun processPacketLocally(packet: MeshPacket, fromPeerId: String?, rssi: Int) {
        when (packet.type) {
            PacketType.ANNOUNCE -> handleAnnounce(packet, rssi)
            PacketType.PUBLIC_CHAT -> handlePublicChat(packet)
            PacketType.ROOM_CHAT -> handleRoomChat(packet)
            PacketType.DIRECT_XX_HANDSHAKE -> handleNoiseXXHandshake(packet)
            PacketType.DIRECT_XX_DATA -> handleNoiseXXData(packet)
            PacketType.DIRECT_X_SEALED -> handleNoiseXSealed(packet)
            PacketType.SOS_BEACON -> handleSosBeacon(packet)
            PacketType.DELIVERY_ACK -> handleSignedAck(packet, isRead = false)
            PacketType.READ_ACK -> handleSignedAck(packet, isRead = true)
            PacketType.CHUNK_DATA -> handleChunkData(packet, fromPeerId)
            PacketType.CHUNK_ACK -> handleChunkAck(packet)
            PacketType.GOSSIP_INVENTORY -> handleGossipInventory(packet, fromPeerId)
            PacketType.GOSSIP_REQUEST -> handleGossipRequest(packet, fromPeerId)
            PacketType.TOPOLOGY_PROBE -> handleTopologyProbe(packet)
        }
    }

    private suspend fun handleAnnounce(packet: MeshPacket, rssi: Int) {
        val obj = runCatching { JSONObject(String(packet.payload, Charsets.UTF_8)) }.getOrNull() ?: return
        val pubHex = obj.optString("pub")
        val name = obj.optString("name").ifBlank { "Node-${packet.originPeerIdHex.take(4).uppercase()}" }
        val bat = obj.optInt("bat", -1)
        val ts = obj.optLong("ts", 0L)
        val tagHex = obj.optString("tag")
        if (pubHex.length != 64) return
        val pubBytes = runCatching { pubHex.hexToByteArray() }.getOrNull() ?: return
        val derivedId = X25519.peerIdHexFromPublicKey(pubBytes)
        if (derivedId != packet.originPeerIdHex) return // Strict cryptographic Peer ID enforcement

        val expectedTag = NoiseProtocol.computeAnnounceTag(pubBytes, packet.originPeerId, name, ts).toHexString()
        if (expectedTag != tagHex) return

        val existing = dao.getPeerById(derivedId)
        dao.upsertPeer(
            PeerEntity(
                peerId = derivedId,
                displayName = existing?.displayName?.takeIf { existing.isVerifiedQr } ?: name,
                pubKeyHex = pubHex,
                rssi = if (packet.hopCount == 0) rssi else (existing?.rssi ?: rssi),
                hopDistance = packet.hopCount + 1,
                isFavorite = existing?.isFavorite ?: false,
                isVerifiedQr = existing?.isVerifiedQr ?: false,
                batteryPct = bat,
                latitude = existing?.latitude,
                longitude = existing?.longitude,
                lastSeenMs = System.currentTimeMillis(),
                isOnline = true,
                isDirectLink = packet.hopCount == 0
            )
        )
        // Flush any buffered encrypted outbox messages for this peer immediately
        flushPendingOutboxForPeer(derivedId)
    }

    private suspend fun handlePublicChat(packet: MeshPacket) {
        val raw = decodePayloadBytes(packet) ?: return
        val obj = runCatching { JSONObject(String(raw, Charsets.UTF_8)) }.getOrNull() ?: return
        val msgId = obj.optString("id", packet.packetIdHex)
        val senderPeer = dao.getPeerById(packet.originPeerIdHex)
        val entity = MessageEntity(
            id = msgId,
            channelType = ChannelType.MESH,
            channelKey = "#mesh",
            senderPeerId = packet.originPeerIdHex,
            senderName = obj.optString("sender", senderPeer?.displayName ?: "Node-${packet.originPeerIdHex.take(4).uppercase()}"),
            isOutgoing = false,
            content = obj.optString("text", ""),
            replyToId = obj.optString("replyId").ifBlank { null },
            replyToSender = obj.optString("replySender").ifBlank { null },
            replyToPreview = obj.optString("replyPreview").ifBlank { null },
            mediaType = obj.optString("mediaType", MediaType.TEXT),
            mediaDurationMs = obj.optLong("durationMs", 0L),
            hopCount = packet.hopCount,
            isVerified = senderPeer?.isVerifiedQr == true,
            cryptoMode = CryptoMode.NONE,
            deliveryStatus = DeliveryStatus.DELIVERED,
            latitude = if (obj.has("lat")) obj.optDouble("lat") else null,
            longitude = if (obj.has("lon")) obj.optDouble("lon") else null,
            batteryPct = if (obj.has("bat")) obj.optInt("bat") else null,
            timestamp = obj.optLong("ts", System.currentTimeMillis())
        )
        dao.upsertMessage(entity)
        obj.optString("transferId").takeIf { it.isNotBlank() }?.let { tid ->
            transferMetadata[tid] = obj
        }
    }

    private suspend fun handleRoomChat(packet: MeshPacket) {
        val raw = decodePayloadBytes(packet) ?: return
        val wrapper = runCatching { JSONObject(String(raw, Charsets.UTF_8)) }.getOrNull() ?: return
        val roomName = wrapper.optString("room").ifBlank { return }
        val room = dao.getRoom(roomName) ?: return

        val innerJson = if (wrapper.optBoolean("enc", false)) {
            val password = room.localPassword ?: return
            val ctBytes = runCatching { wrapper.optString("ct").hexToByteArray() }.getOrNull() ?: return
            val plain = runCatching {
                NoiseProtocol.RoomAesCipher.decrypt(roomName, password, ctBytes)
            }.getOrNull() ?: return
            runCatching { JSONObject(String(plain, Charsets.UTF_8)) }.getOrNull() ?: return
        } else {
            wrapper
        }

        val senderPeer = dao.getPeerById(packet.originPeerIdHex)
        val entity = MessageEntity(
            id = innerJson.optString("id", packet.packetIdHex),
            channelType = ChannelType.ROOM,
            channelKey = roomName,
            senderPeerId = packet.originPeerIdHex,
            senderName = innerJson.optString("sender", senderPeer?.displayName ?: "Node-${packet.originPeerIdHex.take(4).uppercase()}"),
            isOutgoing = false,
            content = innerJson.optString("text", ""),
            replyToId = innerJson.optString("replyId").ifBlank { null },
            replyToSender = innerJson.optString("replySender").ifBlank { null },
            replyToPreview = innerJson.optString("replyPreview").ifBlank { null },
            mediaType = innerJson.optString("mediaType", MediaType.TEXT),
            hopCount = packet.hopCount,
            isVerified = senderPeer?.isVerifiedQr == true,
            cryptoMode = if (wrapper.optBoolean("enc", false)) CryptoMode.AES256 else CryptoMode.NONE,
            deliveryStatus = DeliveryStatus.DELIVERED,
            latitude = if (innerJson.has("lat")) innerJson.optDouble("lat") else null,
            longitude = if (innerJson.has("lon")) innerJson.optDouble("lon") else null,
            batteryPct = if (innerJson.has("bat")) innerJson.optInt("bat") else null,
            timestamp = innerJson.optLong("ts", System.currentTimeMillis())
        )
        dao.upsertMessage(entity)
        dao.upsertRoom(room.copy(lastMessagePreview = entity.content.take(48), lastMessageAt = entity.timestamp))
    }

    private suspend fun handleNoiseXXHandshake(packet: MeshPacket) {
        if (packet.payload.isEmpty()) return
        val step = packet.payload[0].toInt()
        val body = packet.payload.copyOfRange(1, packet.payload.size)
        val id = identityManager.current
        val peerId = packet.originPeerIdHex

        when (step) {
            1 -> {
                val session = NoiseProtocol.NoiseXXSession(id.privateKey, id.publicKey, isInitiator = false)
                val msg2 = runCatching { session.readMessage1AndWriteMessage2(body) }.getOrNull() ?: return
                noiseSessions[peerId] = session
                val response = MeshPacket(
                    type = PacketType.DIRECT_XX_HANDSHAKE,
                    ttl = 2,
                    hopCount = 0,
                    flags = PacketFlags.NONE,
                    packetId = MeshPacket.newPacketId(),
                    originPeerId = id.peerIdBytes,
                    targetPeerId = packet.originPeerId,
                    payload = byteArrayOf(2) + msg2
                )
                transmitPacketFn?.invoke(response, null, false)
            }
            2 -> {
                val session = noiseSessions[peerId] ?: return
                val msg3 = runCatching { session.readMessage2AndWriteMessage3(body) }.getOrNull() ?: return
                val response = MeshPacket(
                    type = PacketType.DIRECT_XX_HANDSHAKE,
                    ttl = 2,
                    hopCount = 0,
                    flags = PacketFlags.NONE,
                    packetId = MeshPacket.newPacketId(),
                    originPeerId = id.peerIdBytes,
                    targetPeerId = packet.originPeerId,
                    payload = byteArrayOf(3) + msg3
                )
                transmitPacketFn?.invoke(response, null, false)
            }
            3 -> {
                val session = noiseSessions[peerId] ?: return
                runCatching { session.readMessage3(body) }
            }
        }
    }

    private suspend fun handleNoiseXXData(packet: MeshPacket) {
        val session = noiseSessions[packet.originPeerIdHex] ?: return
        val recvCipher = session.recvCipher ?: return
        val plain = runCatching { recvCipher.decrypt(packet.payload) }.getOrNull() ?: return
        ingestDecryptedDirectPayload(
            senderPeerIdHex = packet.originPeerIdHex,
            senderPubKey = session.remoteStaticPublic,
            plainBytes = plain,
            hopCount = packet.hopCount,
            cryptoMode = CryptoMode.NOISE_XX
        )
    }

    private suspend fun handleNoiseXSealed(packet: MeshPacket) {
        val id = identityManager.current
        val unsealed = runCatching {
            NoiseProtocol.unsealNoiseX(id.privateKey, id.publicKey, packet.payload)
        }.getOrNull() ?: return

        ingestDecryptedDirectPayload(
            senderPeerIdHex = unsealed.senderPeerIdHex,
            senderPubKey = unsealed.senderPublicKey,
            plainBytes = unsealed.plaintext,
            hopCount = packet.hopCount,
            cryptoMode = CryptoMode.NOISE_X
        )
    }

    private suspend fun ingestDecryptedDirectPayload(
        senderPeerIdHex: String,
        senderPubKey: ByteArray?,
        plainBytes: ByteArray,
        hopCount: Int,
        cryptoMode: String
    ) {
        val obj = runCatching { JSONObject(String(plainBytes, Charsets.UTF_8)) }.getOrNull() ?: return
        val msgId = obj.optString("id", UUID.randomUUID().toString())
        val existingPeer = dao.getPeerById(senderPeerIdHex)
        val resolvedPubHex = senderPubKey?.toHexString() ?: existingPeer?.pubKeyHex ?: ""
        val senderName = obj.optString("sender", existingPeer?.displayName ?: "Node-${senderPeerIdHex.take(4).uppercase()}")

        if (existingPeer == null && resolvedPubHex.length == 64) {
            dao.upsertPeer(
                PeerEntity(
                    peerId = senderPeerIdHex,
                    displayName = senderName,
                    pubKeyHex = resolvedPubHex,
                    hopDistance = hopCount + 1,
                    lastSeenMs = System.currentTimeMillis(),
                    isOnline = true
                )
            )
        }

        val mediaType = obj.optString("mediaType", MediaType.TEXT)
        val entity = MessageEntity(
            id = msgId,
            channelType = ChannelType.DIRECT,
            channelKey = senderPeerIdHex,
            senderPeerId = senderPeerIdHex,
            senderName = senderName,
            isOutgoing = false,
            content = obj.optString("text", ""),
            replyToId = obj.optString("replyId").ifBlank { null },
            replyToSender = obj.optString("replySender").ifBlank { null },
            replyToPreview = obj.optString("replyPreview").ifBlank { null },
            mediaType = mediaType,
            mediaDurationMs = obj.optLong("durationMs", 0L),
            hopCount = hopCount,
            isVerified = existingPeer?.isVerifiedQr == true,
            cryptoMode = cryptoMode,
            deliveryStatus = DeliveryStatus.DELIVERED,
            latitude = if (obj.has("lat")) obj.optDouble("lat") else null,
            longitude = if (obj.has("lon")) obj.optDouble("lon") else null,
            batteryPct = if (obj.has("bat")) obj.optInt("bat") else null,
            sosCode = obj.optString("sosCode").ifBlank { null },
            timestamp = obj.optLong("ts", System.currentTimeMillis())
        )
        dao.upsertMessage(entity)

        if (mediaType == MediaType.SOS) {
            onSosAlertReceived(senderName, entity.content)
        }

        // Send cryptographically signed DELIVERY_ACK back over mesh
        if (resolvedPubHex.length == 64) {
            sendSignedAck(senderPeerIdHex, resolvedPubHex, msgId, isRead = false)
        }
    }

    private suspend fun handleSosBeacon(packet: MeshPacket) {
        val raw = decodePayloadBytes(packet) ?: return
        val obj = runCatching { JSONObject(String(raw, Charsets.UTF_8)) }.getOrNull() ?: return
        val senderPeer = dao.getPeerById(packet.originPeerIdHex)
        val senderName = obj.optString("sender", senderPeer?.displayName ?: "SOS-${packet.originPeerIdHex.take(4).uppercase()}")
        val lat = if (obj.has("lat")) obj.optDouble("lat") else null
        val lon = if (obj.has("lon")) obj.optDouble("lon") else null
        val bat = if (obj.has("bat")) obj.optInt("bat") else null

        if (senderPeer != null && lat != null && lon != null) {
            dao.upsertPeer(senderPeer.copy(latitude = lat, longitude = lon, batteryPct = bat ?: senderPeer.batteryPct))
        }

        val entity = MessageEntity(
            id = obj.optString("id", packet.packetIdHex),
            channelType = ChannelType.MESH,
            channelKey = "#mesh",
            senderPeerId = packet.originPeerIdHex,
            senderName = senderName,
            isOutgoing = false,
            content = obj.optString("text", "EMERGENCY SOS BEACON"),
            mediaType = MediaType.SOS,
            hopCount = packet.hopCount,
            isVerified = senderPeer?.isVerifiedQr == true,
            cryptoMode = CryptoMode.NONE,
            deliveryStatus = DeliveryStatus.DELIVERED,
            latitude = lat,
            longitude = lon,
            batteryPct = bat,
            sosCode = obj.optString("sosCode", "SOS"),
            timestamp = obj.optLong("ts", System.currentTimeMillis())
        )
        dao.upsertMessage(entity)
        onSosAlertReceived(senderName, entity.content)
    }

    /**
     * True Signed ACKs: updates Delivered or Read ONLY when the cryptographic ECDH-HMAC proof verifies.
     */
    private suspend fun handleSignedAck(packet: MeshPacket, isRead: Boolean) {
        val obj = runCatching { JSONObject(String(packet.payload, Charsets.UTF_8)) }.getOrNull() ?: return
        val msgId = obj.optString("msgId").ifBlank { return }
        val proofHex = obj.optString("proof").ifBlank { return }
        val peer = dao.getPeerById(packet.originPeerIdHex) ?: return
        if (peer.pubKeyHex.length != 64) return

        val remotePub = runCatching { peer.pubKeyHex.hexToByteArray() }.getOrNull() ?: return
        val proofBytes = runCatching { proofHex.hexToByteArray() }.getOrNull() ?: return
        val ackType = if (isRead) PacketType.READ_ACK.code else PacketType.DELIVERY_ACK.code

        val valid = NoiseProtocol.verifyAckProof(
            localPrivateKey = identityManager.current.privateKey,
            remotePublicKey = remotePub,
            ackType = ackType,
            messageId = msgId,
            proof = proofBytes
        )
        if (!valid) return // Reject unsigned or forged ACKs!

        val newStatus = if (isRead) DeliveryStatus.READ else DeliveryStatus.DELIVERED
        val existing = dao.getMessageById(msgId)
        if (existing != null && !(existing.deliveryStatus == DeliveryStatus.READ && !isRead)) {
            dao.updateDeliveryStatus(msgId, newStatus)
        }
        dao.deleteOutbox(msgId)

        val sentAt = pendingAckTimestamps.remove(msgId)
        val latency = if (sentAt != null) (System.currentTimeMillis() - sentAt).coerceAtLeast(1L) else 0L
        _metrics.update { m ->
            val nextAvg = if (latency > 0L) {
                if (m.avgAckLatencyMs == 0L) latency else (m.avgAckLatencyMs * 3 + latency) / 4
            } else {
                m.avgAckLatencyMs
            }
            m.copy(
                signedDeliveryAcks = m.signedDeliveryAcks + if (!isRead) 1 else 0,
                signedReadAcks = m.signedReadAcks + if (isRead) 1 else 0,
                avgAckLatencyMs = nextAvg
            )
        }
    }

    private suspend fun handleChunkData(packet: MeshPacket, fromPeerId: String?) {
        val frame = ChunkTransferAssembler.ChunkFrame.decode(packet.payload) ?: return
        val result = chunkAssembler.acceptChunk(frame)

        // Send Windowed Chunk ACK back on every window boundary or completion
        if ((frame.chunkIndex + 1) % MeshConstants.CHUNK_WINDOW_SIZE == 0 || result.completedBytes != null) {
            val ackPacket = MeshPacket(
                type = PacketType.CHUNK_ACK,
                ttl = 3,
                hopCount = 0,
                flags = PacketFlags.NONE,
                packetId = MeshPacket.newPacketId(),
                originPeerId = identityManager.current.peerIdBytes,
                targetPeerId = packet.originPeerId,
                payload = result.ackFrame.encode()
            )
            transmitPacketFn?.invoke(ackPacket, null, false)
        }

        val completeData = result.completedBytes ?: return
        val ext = if (result.mediaTypeCode == 1.toByte()) "ogg" else "webp"
        val file = File(janitor.mediaDir, "rx_${frame.transferId}.$ext")
        file.writeBytes(completeData)
        janitor.enforceMediaCap()

        val meta = transferMetadata.remove(frame.transferId)
        val msgId = meta?.optString("id") ?: frame.transferId
        val existing = dao.getMessageById(msgId)
        if (existing != null) {
            dao.upsertMessage(existing.copy(mediaPath = file.absolutePath, mediaSizeBytes = completeData.size))
        } else {
            val senderPeer = dao.getPeerById(packet.originPeerIdHex)
            dao.upsertMessage(
                MessageEntity(
                    id = msgId,
                    channelType = if (packet.isBroadcast) ChannelType.MESH else ChannelType.DIRECT,
                    channelKey = if (packet.isBroadcast) "#mesh" else packet.originPeerIdHex,
                    senderPeerId = packet.originPeerIdHex,
                    senderName = senderPeer?.displayName ?: "Node-${packet.originPeerIdHex.take(4).uppercase()}",
                    isOutgoing = false,
                    content = if (result.mediaTypeCode == 1.toByte()) "Voice message" else "Image attachment",
                    mediaType = if (result.mediaTypeCode == 1.toByte()) MediaType.OPUS else MediaType.WEBP,
                    mediaPath = file.absolutePath,
                    mediaSizeBytes = completeData.size,
                    hopCount = packet.hopCount,
                    isVerified = senderPeer?.isVerifiedQr == true,
                    deliveryStatus = DeliveryStatus.DELIVERED
                )
            )
        }
    }

    private fun handleChunkAck(packet: MeshPacket) {
        val ack = ChunkTransferAssembler.ChunkAckFrame.decode(packet.payload) ?: return
        MeshEngine.onChunkAckFromRouter(ack)
    }

    private suspend fun handleGossipInventory(packet: MeshPacket, fromPeerId: String?) {
        val arr = runCatching { JSONArray(String(packet.payload, Charsets.UTF_8)) }.getOrNull() ?: return
        val missing = JSONArray()
        for (i in 0 until arr.length()) {
            val pid = arr.optString(i)
            if (pid.isNotBlank() && dao.getGossipById(pid) == null) {
                missing.put(pid)
                if (missing.length() >= 12) break
            }
        }
        if (missing.length() > 0) {
            val req = MeshPacket(
                type = PacketType.GOSSIP_REQUEST,
                ttl = 1,
                hopCount = 0,
                flags = PacketFlags.NONE,
                packetId = MeshPacket.newPacketId(),
                originPeerId = identityManager.current.peerIdBytes,
                targetPeerId = packet.originPeerId,
                payload = missing.toString().toByteArray(Charsets.UTF_8)
            )
            transmitPacketFn?.invoke(req, null, false)
        }
    }

    private suspend fun handleGossipRequest(packet: MeshPacket, fromPeerId: String?) {
        val arr = runCatching { JSONArray(String(packet.payload, Charsets.UTF_8)) }.getOrNull() ?: return
        for (i in 0 until minOf(arr.length(), 12)) {
            val pid = arr.optString(i)
            val entry = dao.getGossipById(pid) ?: continue
            val decoded = MeshPacket.decode(entry.payload) ?: continue
            transmitPacketFn?.invoke(decoded, null, false)
            delay(40L)
        }
    }

    private fun handleTopologyProbe(packet: MeshPacket) {
        val arr = runCatching { JSONArray(String(packet.payload, Charsets.UTF_8)) }.getOrNull() ?: return
        val neighbors = HashSet<String>()
        for (i in 0 until minOf(arr.length(), MeshConstants.TOPOLOGY_NEIGHBOR_CAP)) {
            val id = arr.optString(i)
            if (id.length == 16) neighbors.add(id)
        }
        topologyMap[packet.originPeerIdHex] = NeighborTopology(neighbors, System.currentTimeMillis())
        _metrics.update { it.copy(topologyKnownNodes = topologyMap.size) }
    }

    // --- Outgoing Message APIs ---

    fun sendPublicMessage(
        text: String,
        replyTo: MessageEntity? = null,
        mediaType: String = MediaType.TEXT,
        mediaFile: File? = null,
        durationMs: Long = 0L,
        lat: Double? = null,
        lon: Double? = null,
        batteryPct: Int? = null
    ) {
        meshScope.launch {
            val id = identityManager.current
            val msgId = MeshPacket.newPacketId().toHexString()
            val transferId = if (mediaFile != null) MeshPacket.newPacketId().toHexString() else null
            val now = System.currentTimeMillis()

            val localMsg = MessageEntity(
                id = msgId,
                channelType = ChannelType.MESH,
                channelKey = "#mesh",
                senderPeerId = id.peerIdHex,
                senderName = currentSettings.callsign,
                isOutgoing = true,
                content = text,
                replyToId = replyTo?.id,
                replyToSender = replyTo?.senderName,
                replyToPreview = replyTo?.content?.take(64),
                mediaType = mediaType,
                mediaPath = mediaFile?.absolutePath,
                mediaSizeBytes = mediaFile?.length()?.toInt() ?: 0,
                mediaDurationMs = durationMs,
                hopCount = 0,
                isVerified = true,
                cryptoMode = CryptoMode.NONE,
                deliveryStatus = DeliveryStatus.SENDING,
                latitude = lat,
                longitude = lon,
                batteryPct = batteryPct,
                timestamp = now
            )
            dao.upsertMessage(localMsg)

            val json = JSONObject().apply {
                put("id", msgId)
                put("sender", currentSettings.callsign)
                put("text", text)
                put("mediaType", mediaType)
                put("ts", now)
                if (durationMs > 0L) put("durationMs", durationMs)
                if (transferId != null) put("transferId", transferId)
                replyTo?.let {
                    put("replyId", it.id)
                    put("replySender", it.senderName)
                    put("replyPreview", it.content.take(64))
                }
                if (lat != null && lon != null) {
                    put("lat", lat)
                    put("lon", lon)
                }
                if (batteryPct != null) put("bat", batteryPct)
            }.toString().toByteArray(Charsets.UTF_8)

            val (encodedPayload, flags) = maybeCompress(json, PacketFlags.NONE)
            val packet = MeshPacket(
                type = PacketType.PUBLIC_CHAT,
                ttl = currentEffectiveTtl(),
                hopCount = 0,
                flags = flags,
                packetId = msgId.hexToByteArray(),
                originPeerId = id.peerIdBytes,
                targetPeerId = MeshConstants.BROADCAST_PEER_ID,
                payload = encodedPayload
            )
            sendWithRapidBurst(packet, burstCount = MeshConstants.NORMAL_BURST_COUNT, highPriority = false)
            dao.updateDeliveryStatus(msgId, DeliveryStatus.SENT)

            if (mediaFile != null && transferId != null && mediaFile.exists()) {
                streamMediaToPeers(
                    targetPeerIdHex = null,
                    transferId = transferId,
                    mediaType = mediaType,
                    rawBytes = mediaFile.readBytes()
                )
            }
        }
    }

    fun sendRoomMessage(
        room: RoomEntity,
        text: String,
        replyTo: MessageEntity? = null,
        mediaType: String = MediaType.TEXT,
        mediaFile: File? = null,
        durationMs: Long = 0L,
        lat: Double? = null,
        lon: Double? = null,
        batteryPct: Int? = null
    ) {
        meshScope.launch {
            val id = identityManager.current
            val msgId = MeshPacket.newPacketId().toHexString()
            val now = System.currentTimeMillis()
            val encrypted = room.isPasswordProtected && !room.localPassword.isNullOrBlank()

            val localMsg = MessageEntity(
                id = msgId,
                channelType = ChannelType.ROOM,
                channelKey = room.roomName,
                senderPeerId = id.peerIdHex,
                senderName = currentSettings.callsign,
                isOutgoing = true,
                content = text,
                replyToId = replyTo?.id,
                replyToSender = replyTo?.senderName,
                replyToPreview = replyTo?.content?.take(64),
                mediaType = mediaType,
                mediaPath = mediaFile?.absolutePath,
                mediaSizeBytes = mediaFile?.length()?.toInt() ?: 0,
                mediaDurationMs = durationMs,
                hopCount = 0,
                isVerified = true,
                cryptoMode = if (encrypted) CryptoMode.AES256 else CryptoMode.NONE,
                deliveryStatus = DeliveryStatus.SENDING,
                latitude = lat,
                longitude = lon,
                batteryPct = batteryPct,
                timestamp = now
            )
            dao.upsertMessage(localMsg)
            dao.upsertRoom(room.copy(lastMessagePreview = text.take(48), lastMessageAt = now))

            val inner = JSONObject().apply {
                put("id", msgId)
                put("room", room.roomName)
                put("sender", currentSettings.callsign)
                put("text", text)
                put("mediaType", mediaType)
                put("ts", now)
                replyTo?.let {
                    put("replyId", it.id)
                    put("replySender", it.senderName)
                    put("replyPreview", it.content.take(64))
                }
                if (lat != null && lon != null) {
                    put("lat", lat)
                    put("lon", lon)
                }
                if (batteryPct != null) put("bat", batteryPct)
            }

            val wireJson = if (encrypted) {
                val ct = NoiseProtocol.RoomAesCipher.encrypt(
                    room.roomName,
                    room.localPassword!!,
                    inner.toString().toByteArray(Charsets.UTF_8)
                )
                JSONObject().apply {
                    put("room", room.roomName)
                    put("enc", true)
                    put("ct", ct.toHexString())
                }
            } else {
                inner.put("enc", false)
            }

            val (payloadBytes, flags) = maybeCompress(wireJson.toString().toByteArray(Charsets.UTF_8), PacketFlags.NONE)
            val packet = MeshPacket(
                type = PacketType.ROOM_CHAT,
                ttl = currentEffectiveTtl(),
                hopCount = 0,
                flags = flags,
                packetId = msgId.hexToByteArray(),
                originPeerId = id.peerIdBytes,
                targetPeerId = MeshConstants.BROADCAST_PEER_ID,
                payload = payloadBytes
            )
            sendWithRapidBurst(packet, burstCount = MeshConstants.NORMAL_BURST_COUNT, highPriority = false)
            dao.updateDeliveryStatus(msgId, DeliveryStatus.SENT)
        }
    }

    /**
     * Sends an end-to-end encrypted 1-on-1 Direct Message:
     * - Uses Noise XX when peer is in direct range with an established session.
     * - Uses Noise X (Sealed Sender) over the 7-hop BLE chain when multi-hop or initiating.
     * - Stores in Encrypted Outbox & Spray-and-Wait Courier pool for zero stalls.
     */
    fun sendDirectMessage(
        peer: PeerEntity,
        text: String,
        replyTo: MessageEntity? = null,
        mediaType: String = MediaType.TEXT,
        mediaFile: File? = null,
        durationMs: Long = 0L,
        lat: Double? = null,
        lon: Double? = null,
        batteryPct: Int? = null,
        sosCode: String? = null
    ) {
        meshScope.launch {
            val id = identityManager.current
            val msgId = MeshPacket.newPacketId().toHexString()
            val transferId = if (mediaFile != null) MeshPacket.newPacketId().toHexString() else null
            val now = System.currentTimeMillis()
            val isDirect = isDirectPeerFn?.invoke(peer.peerId) == true
            val existingSession = noiseSessions[peer.peerId]
            val useNoiseXX = isDirect && existingSession?.isEstablished == true
            val cryptoMode = if (useNoiseXX) CryptoMode.NOISE_XX else CryptoMode.NOISE_X

            val localMsg = MessageEntity(
                id = msgId,
                channelType = ChannelType.DIRECT,
                channelKey = peer.peerId,
                senderPeerId = id.peerIdHex,
                senderName = currentSettings.callsign,
                isOutgoing = true,
                content = text,
                replyToId = replyTo?.id,
                replyToSender = replyTo?.senderName,
                replyToPreview = replyTo?.content?.take(64),
                mediaType = mediaType,
                mediaPath = mediaFile?.absolutePath,
                mediaSizeBytes = mediaFile?.length()?.toInt() ?: 0,
                mediaDurationMs = durationMs,
                hopCount = if (isDirect) 0 else peer.hopDistance,
                isVerified = peer.isVerifiedQr,
                cryptoMode = cryptoMode,
                deliveryStatus = DeliveryStatus.SENDING,
                latitude = lat,
                longitude = lon,
                batteryPct = batteryPct,
                sosCode = sosCode,
                timestamp = now
            )
            dao.upsertMessage(localMsg)
            pendingAckTimestamps[msgId] = now

            // If directly in range and no Noise XX session yet, kick off handshake for next messages
            if (isDirect && existingSession == null) {
                initiateNoiseXXHandshake(peer.peerId)
            }

            val plainJson = JSONObject().apply {
                put("id", msgId)
                put("sender", currentSettings.callsign)
                put("text", text)
                put("mediaType", mediaType)
                put("ts", now)
                if (durationMs > 0L) put("durationMs", durationMs)
                if (transferId != null) put("transferId", transferId)
                if (sosCode != null) put("sosCode", sosCode)
                replyTo?.let {
                    put("replyId", it.id)
                    put("replySender", it.senderName)
                    put("replyPreview", it.content.take(64))
                }
                if (lat != null && lon != null) {
                    put("lat", lat)
                    put("lon", lon)
                }
                if (batteryPct != null) put("bat", batteryPct)
            }.toString().toByteArray(Charsets.UTF_8)

            val packet: MeshPacket? = if (useNoiseXX) {
                val encrypted = existingSession!!.sendCipher!!.encrypt(plainJson)
                MeshPacket(
                    type = PacketType.DIRECT_XX_DATA,
                    ttl = 2,
                    hopCount = 0,
                    flags = PacketFlags.NONE,
                    packetId = msgId.hexToByteArray(),
                    originPeerId = id.peerIdBytes,
                    targetPeerId = peer.peerId.hexToByteArray(),
                    payload = encrypted
                )
            } else if (peer.pubKeyHex.length == 64) {
                val peerPub = peer.pubKeyHex.hexToByteArray()
                val sealed = NoiseProtocol.sealNoiseX(id.privateKey, id.publicKey, peerPub, plainJson)
                val route = findSourceRoute(peer.peerId)
                val flags = if (route.isNotEmpty()) {
                    (PacketFlags.SOURCE_ROUTED.toInt() or PacketFlags.STEALTH_SEALED.toInt()).toByte()
                } else {
                    PacketFlags.STEALTH_SEALED
                }
                MeshPacket(
                    type = PacketType.DIRECT_X_SEALED,
                    ttl = currentEffectiveTtl(),
                    hopCount = 0,
                    flags = flags,
                    packetId = msgId.hexToByteArray(),
                    originPeerId = id.peerIdBytes,
                    targetPeerId = peer.peerId.hexToByteArray(),
                    routePath = route,
                    payload = sealed
                )
            } else {
                null
            }

            if (packet == null) {
                dao.updateDeliveryStatus(msgId, DeliveryStatus.FAILED)
                return@launch
            }

            val encoded = packet.encode()
            // Store in Encrypted Outbox (100 msgs/peer, 24h TTL, max 8 retries)
            dao.insertOutbox(
                OutboxEntity(
                    packetId = msgId,
                    targetPeerId = peer.peerId,
                    encryptedPayload = encoded,
                    retryCount = 0,
                    createdAt = now,
                    expiresAt = now + 86_400_000L
                )
            )
            dao.enforceOutboxCapForPeer(peer.peerId)

            // Also enqueue into Spray-and-Wait Courier pool if <= 16 KiB
            if (encoded.size <= MeshConstants.MAX_COURIER_PAYLOAD_BYTES) {
                val tag = NoiseProtocol.dailyCourierHmacTag(
                    peer.peerId.hexToByteArray(),
                    packet.packetId,
                    now
                ).toHexString()
                dao.insertCourier(
                    CourierEntity(
                        packetId = msgId,
                        dailyHmacTagHex = tag,
                        payload = encoded,
                        remainingCopies = 6, // 4-8 copy budget
                        createdAt = now,
                        expiresAt = now + 21_600_000L
                    )
                )
                dao.enforceCourierPoolCap()
            }

            sendWithRapidBurst(
                packet = packet,
                burstCount = if (sosCode != null) MeshConstants.SOS_BURST_COUNT else MeshConstants.NORMAL_BURST_COUNT,
                highPriority = sosCode != null
            )
            // Status becomes SENT after radio burst; upgrades to DELIVERED/READ ONLY upon signed ACK!
            dao.updateDeliveryStatus(msgId, DeliveryStatus.SENT)

            if (mediaFile != null && transferId != null && mediaFile.exists()) {
                streamMediaToPeers(
                    targetPeerIdHex = peer.peerId,
                    transferId = transferId,
                    mediaType = mediaType,
                    rawBytes = mediaFile.readBytes()
                )
            }
        }
    }

    /**
     * Broadcasts an Emergency SOS Beacon with 5x Rapid Relay Burst.
     * Supports Public #mesh broadcast OR Stealth Favorites-Only Noise X Sealed Sender.
     */
    fun sendSosBeacon(
        statusLabel: String,
        details: String,
        stealthFavoritesOnly: Boolean,
        lat: Double?,
        lon: Double?,
        batteryPct: Int,
        medicalSummary: String?
    ) {
        meshScope.launch {
            val id = identityManager.current
            val msgId = MeshPacket.newPacketId().toHexString()
            val now = System.currentTimeMillis()
            val body = buildString {
                append(statusLabel)
                if (details.isNotBlank()) append(" - ").append(details)
                if (lat != null && lon != null) {
                    append(" | GPS: %.5f, %.5f".format(lat, lon))
                }
                append(" | BAT: $batteryPct%")
                if (!medicalSummary.isNullOrBlank()) {
                    append(" | MED: $medicalSummary")
                }
            }

            if (stealthFavoritesOnly) {
                val favorites = dao.getFavoritePeers().filter { it.pubKeyHex.length == 64 }
                if (favorites.isEmpty()) {
                    // Still log local stealth SOS record in #mesh so user sees confirmation
                    dao.upsertMessage(
                        MessageEntity(
                            id = msgId,
                            channelType = ChannelType.MESH,
                            channelKey = "#mesh",
                            senderPeerId = id.peerIdHex,
                            senderName = currentSettings.callsign,
                            isOutgoing = true,
                            content = "[STEALTH SOS - NO FAVORITES CACHED] $body",
                            mediaType = MediaType.SOS,
                            cryptoMode = CryptoMode.NOISE_X,
                            deliveryStatus = DeliveryStatus.SENT,
                            latitude = lat,
                            longitude = lon,
                            batteryPct = batteryPct,
                            sosCode = statusLabel,
                            timestamp = now
                        )
                    )
                } else {
                    for (fav in favorites) {
                        sendDirectMessage(
                            peer = fav,
                            text = body,
                            mediaType = MediaType.SOS,
                            lat = lat,
                            lon = lon,
                            batteryPct = batteryPct,
                            sosCode = statusLabel
                        )
                    }
                }
                return@launch
            }

            dao.upsertMessage(
                MessageEntity(
                    id = msgId,
                    channelType = ChannelType.MESH,
                    channelKey = "#mesh",
                    senderPeerId = id.peerIdHex,
                    senderName = currentSettings.callsign,
                    isOutgoing = true,
                    content = body,
                    mediaType = MediaType.SOS,
                    isVerified = true,
                    cryptoMode = CryptoMode.NONE,
                    deliveryStatus = DeliveryStatus.SENDING,
                    latitude = lat,
                    longitude = lon,
                    batteryPct = batteryPct,
                    sosCode = statusLabel,
                    timestamp = now
                )
            )

            val json = JSONObject().apply {
                put("id", msgId)
                put("sender", currentSettings.callsign)
                put("text", body)
                put("sosCode", statusLabel)
                put("bat", batteryPct)
                put("ts", now)
                if (lat != null && lon != null) {
                    put("lat", lat)
                    put("lon", lon)
                }
            }.toString().toByteArray(Charsets.UTF_8)

            val (encodedPayload, flags) = maybeCompress(json, PacketFlags.PRIORITY_SOS)
            val packet = MeshPacket(
                type = PacketType.SOS_BEACON,
                ttl = currentEffectiveTtl(),
                hopCount = 0,
                flags = flags,
                packetId = msgId.hexToByteArray(),
                originPeerId = id.peerIdBytes,
                targetPeerId = MeshConstants.BROADCAST_PEER_ID,
                payload = encodedPayload
            )
            sendWithRapidBurst(packet, burstCount = MeshConstants.SOS_BURST_COUNT, highPriority = true)
            dao.updateDeliveryStatus(msgId, DeliveryStatus.SENT)
        }
    }

    /**
     * Sends a cryptographically signed READ_ACK when the user opens a Direct Message thread.
     */
    fun sendReadAckForMessages(peer: PeerEntity, messageIds: List<String>) {
        if (peer.pubKeyHex.length != 64 || messageIds.isEmpty()) return
        meshScope.launch {
            for (msgId in messageIds.take(15)) {
                sendSignedAck(peer.peerId, peer.pubKeyHex, msgId, isRead = true)
            }
        }
    }

    private suspend fun sendSignedAck(targetPeerIdHex: String, targetPubKeyHex: String, msgId: String, isRead: Boolean) {
        val id = identityManager.current
        val remotePub = runCatching { targetPubKeyHex.hexToByteArray() }.getOrNull() ?: return
        val ackType = if (isRead) PacketType.READ_ACK else PacketType.DELIVERY_ACK
        val proof = runCatching {
            NoiseProtocol.signAckProof(id.privateKey, remotePub, ackType.code, msgId)
        }.getOrNull() ?: return

        val payload = JSONObject().apply {
            put("msgId", msgId)
            put("proof", proof.toHexString())
        }.toString().toByteArray(Charsets.UTF_8)

        val packet = MeshPacket(
            type = ackType,
            ttl = currentEffectiveTtl(),
            hopCount = 0,
            flags = PacketFlags.NONE,
            packetId = MeshPacket.newPacketId(),
            originPeerId = id.peerIdBytes,
            targetPeerId = targetPeerIdHex.hexToByteArray(),
            routePath = findSourceRoute(targetPeerIdHex),
            payload = payload
        )
        transmitPacketFn?.invoke(packet, null, false)
    }

    private suspend fun initiateNoiseXXHandshake(peerIdHex: String) {
        val id = identityManager.current
        val session = NoiseProtocol.NoiseXXSession(id.privateKey, id.publicKey, isInitiator = true)
        val msg1 = session.writeMessage1()
        noiseSessions[peerIdHex] = session
        val packet = MeshPacket(
            type = PacketType.DIRECT_XX_HANDSHAKE,
            ttl = 2,
            hopCount = 0,
            flags = PacketFlags.NONE,
            packetId = MeshPacket.newPacketId(),
            originPeerId = id.peerIdBytes,
            targetPeerId = peerIdHex.hexToByteArray(),
            payload = byteArrayOf(1) + msg1
        )
        transmitPacketFn?.invoke(packet, null, false)
    }

    private suspend fun streamMediaToPeers(
        targetPeerIdHex: String?,
        transferId: String,
        mediaType: String,
        rawBytes: ByteArray
    ) {
        val id = identityManager.current
        val mediaCode: Byte = if (mediaType == MediaType.OPUS) 1 else 2
        val chunks = chunkAssembler.splitIntoCompressedChunks(transferId, mediaCode, rawBytes)
        val targetBytes = targetPeerIdHex?.hexToByteArray() ?: MeshConstants.BROADCAST_PEER_ID
        val ttl = currentEffectiveTtl()

        if (targetPeerIdHex != null) {
            sendMediaChunksFn?.invoke(targetPeerIdHex, id.peerIdBytes, targetBytes, transferId, chunks, ttl)
        } else {
            val onlinePeers = dao.getOnlinePeers().take(MeshConstants.MAX_GATT_LINKS)
            for (peer in onlinePeers) {
                sendMediaChunksFn?.invoke(peer.peerId, id.peerIdBytes, targetBytes, transferId, chunks, ttl)
            }
        }
    }

    private suspend fun sendWithRapidBurst(packet: MeshPacket, burstCount: Int, highPriority: Boolean) {
        onAcquireRelayWakeLock()
        val now = System.currentTimeMillis()
        markSeen(packet.packetIdHex, now)

        // Store in Gossip Cache for 15s sync
        dao.insertGossip(
            GossipCacheEntity(
                packetId = packet.packetIdHex,
                payload = packet.encode(),
                createdAt = now,
                expiresAt = now + 21_600_000L
            )
        )

        repeat(burstCount) { idx ->
            transmitPacketFn?.invoke(packet, null, highPriority)
            _metrics.update { it.copy(packetsSent = it.packetsSent + 1) }
            if (idx < burstCount - 1) {
                delay(MeshConstants.BURST_SPACING_MS)
            }
        }
    }

    private suspend fun relayWithJitter(packet: MeshPacket, excludePeerId: String?) {
        val clampedTtl = minOf(packet.ttl - 1, currentEffectiveTtl() - 1)
        if (clampedTtl <= 0) return

        // 10-220 ms randomized jitter to prevent BLE broadcast collisions
        delay(Random.nextLong(10L, 221L))
        onAcquireRelayWakeLock()

        val remainingRoute = if (packet.routePath.isNotEmpty() &&
            packet.routePath.first().toHexString() == identityManager.current.peerIdHex
        ) {
            packet.routePath.drop(1)
        } else {
            packet.routePath
        }
        val forwarded = packet.nextHopCopy(newTtl = clampedTtl, remainingRoute = remainingRoute)
        val isSos = (packet.flags.toInt() and PacketFlags.PRIORITY_SOS.toInt()) != 0
        transmitPacketFn?.invoke(forwarded, excludePeerId, isSos)
        _metrics.update { it.copy(packetsRelayed = it.packetsRelayed + 1) }
    }

    private suspend fun runGossipInventoryBroadcast() {
        val ids = dao.getGossipPacketIds(System.currentTimeMillis()).take(24)
        if (ids.isEmpty()) return
        val arr = JSONArray(ids)
        val packet = MeshPacket(
            type = PacketType.GOSSIP_INVENTORY,
            ttl = 1,
            hopCount = 0,
            flags = PacketFlags.NONE,
            packetId = MeshPacket.newPacketId(),
            originPeerId = identityManager.current.peerIdBytes,
            targetPeerId = MeshConstants.BROADCAST_PEER_ID,
            payload = arr.toString().toByteArray(Charsets.UTF_8)
        )
        transmitPacketFn?.invoke(packet, null, false)
    }

    private suspend fun flushPendingOutbox() {
        val now = System.currentTimeMillis()
        val pending = dao.getPendingOutboxBatch(now)
        for (entry in pending) {
            val packet = MeshPacket.decode(entry.encryptedPayload) ?: continue
            transmitPacketFn?.invoke(packet, null, false)
            dao.incrementOutboxRetry(entry.packetId)
        }
    }

    private suspend fun flushPendingOutboxForPeer(peerIdHex: String) {
        val now = System.currentTimeMillis()
        val pending = dao.getPendingOutboxForPeer(peerIdHex, now)
        for (entry in pending) {
            val packet = MeshPacket.decode(entry.encryptedPayload) ?: continue
            transmitPacketFn?.invoke(packet, null, false)
            dao.incrementOutboxRetry(entry.packetId)
        }
    }

    private suspend fun relayActiveCouriers() {
        val now = System.currentTimeMillis()
        val couriers = dao.getActiveCouriers(now)
        for (courier in couriers) {
            val packet = MeshPacket.decode(courier.payload) ?: continue
            transmitPacketFn?.invoke(packet, null, false)
            dao.updateCourierCopies(courier.packetId, (courier.remainingCopies - 1).coerceAtLeast(0))
        }
    }

    private suspend fun broadcastTopologyProbe() {
        val online = dao.getOnlinePeers().take(MeshConstants.TOPOLOGY_NEIGHBOR_CAP).map { it.peerId }
        val payload = JSONArray(online).toString().toByteArray(Charsets.UTF_8)
        val packet = MeshPacket(
            type = PacketType.TOPOLOGY_PROBE,
            ttl = 1,
            hopCount = 0,
            flags = PacketFlags.NONE,
            packetId = MeshPacket.newPacketId(),
            originPeerId = identityManager.current.peerIdBytes,
            targetPeerId = MeshConstants.BROADCAST_PEER_ID,
            payload = payload
        )
        transmitPacketFn?.invoke(packet, null, false)
    }

    /**
     * Shallow 60s Topology Map Source Route lookup (2-hop path) with automatic flood fallback.
     */
    private fun findSourceRoute(targetPeerIdHex: String): List<ByteArray> {
        pruneTopologyMap()
        for ((neighborId, info) in topologyMap) {
            if (info.neighbors.contains(targetPeerIdHex)) {
                return listOf(neighborId.hexToByteArray(), targetPeerIdHex.hexToByteArray())
            }
        }
        return emptyList()
    }

    private fun pruneTopologyMap() {
        val cutoff = System.currentTimeMillis() - MeshConstants.TOPOLOGY_TTL_MS
        topologyMap.entries.removeIf { it.value.updatedAtMs < cutoff }
        _metrics.update { it.copy(topologyKnownNodes = topologyMap.size) }
    }

    @Synchronized
    private fun isDuplicatePacket(packetIdHex: String, nowMs: Long): Boolean {
        val existing = seenCache[packetIdHex]
        if (existing != null && (nowMs - existing) <= MeshConstants.SEEN_CACHE_TTL_MS) {
            return true
        }
        seenCache[packetIdHex] = nowMs
        return false
    }

    @Synchronized
    private fun markSeen(packetIdHex: String, nowMs: Long) {
        seenCache[packetIdHex] = nowMs
    }

    private fun maybeCompress(raw: ByteArray, baseFlags: Byte): Pair<ByteArray, Byte> {
        if (raw.size < 64) return raw to baseFlags
        val compressed = Lz4Codec.compress(raw)
        return if (compressed.size < raw.size) {
            compressed to (baseFlags.toInt() or PacketFlags.COMPRESSED_LZ4.toInt()).toByte()
        } else {
            raw to baseFlags
        }
    }

    private fun decodePayloadBytes(packet: MeshPacket): ByteArray? {
        val isCompressed = (packet.flags.toInt() and PacketFlags.COMPRESSED_LZ4.toInt()) != 0
        return if (isCompressed) {
            runCatching { Lz4Codec.decompress(packet.payload) }.getOrNull()
        } else {
            packet.payload
        }
    }

    fun clearSessionCachesForPanicWipe() {
        noiseSessions.clear()
        topologyMap.clear()
        pendingAckTimestamps.clear()
        transferMetadata.clear()
        synchronized(this) { seenCache.clear() }
    }
}
