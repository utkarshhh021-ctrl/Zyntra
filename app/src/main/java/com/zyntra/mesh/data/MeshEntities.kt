package com.zyntra.mesh.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

object ChannelType {
    const val MESH = "MESH"
    const val DIRECT = "DIRECT"
    const val ROOM = "ROOM"
}

object MediaType {
    const val TEXT = "TEXT"
    const val OPUS = "OPUS"
    const val WEBP = "WEBP"
    const val LOCATION = "LOCATION"
    const val SOS = "SOS"
}

object CryptoMode {
    const val NONE = "NONE"
    const val NOISE_XX = "NOISE_XX"
    const val NOISE_X = "NOISE_X"
    const val AES256 = "AES256"
}

object DeliveryStatus {
    const val SENDING = "SENDING"
    const val SENT = "SENT"
    const val DELIVERED = "DELIVERED"
    const val READ = "READ"
    const val FAILED = "FAILED"
}

@Entity(
    tableName = "messages",
    indices = [
        Index(value = ["channelType", "channelKey", "timestamp"]),
        Index(value = ["timestamp"])
    ]
)
data class MessageEntity(
    @PrimaryKey val id: String,
    val channelType: String,
    val channelKey: String,
    val senderPeerId: String,
    val senderName: String,
    val isOutgoing: Boolean,
    val content: String,
    val replyToId: String? = null,
    val replyToSender: String? = null,
    val replyToPreview: String? = null,
    val mediaType: String = MediaType.TEXT,
    val mediaPath: String? = null,
    val mediaSizeBytes: Int = 0,
    val mediaDurationMs: Long = 0L,
    val hopCount: Int = 0,
    val isVerified: Boolean = false,
    val cryptoMode: String = CryptoMode.NONE,
    val deliveryStatus: String = DeliveryStatus.SENT,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val batteryPct: Int? = null,
    val sosCode: String? = null,
    val timestamp: Long = System.currentTimeMillis()
)

@Entity(tableName = "peers")
data class PeerEntity(
    @PrimaryKey val peerId: String, // Strict 8-byte Cryptographic Peer ID (16 hex chars)
    val displayName: String,
    val pubKeyHex: String,
    val rssi: Int = -100,
    val hopDistance: Int = 1,
    val isFavorite: Boolean = false,
    val isVerifiedQr: Boolean = false,
    val batteryPct: Int = -1,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val lastSeenMs: Long = System.currentTimeMillis(),
    val isOnline: Boolean = true,
    val isDirectLink: Boolean = false
)

@Entity(tableName = "rooms")
data class RoomEntity(
    @PrimaryKey val roomName: String,
    val isPasswordProtected: Boolean = false,
    val passwordHashHex: String? = null,
    val localPassword: String? = null,
    val lastMessagePreview: String = "",
    val lastMessageAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "outbox",
    indices = [Index(value = ["targetPeerId", "createdAt"])]
)
data class OutboxEntity(
    @PrimaryKey val packetId: String,
    val targetPeerId: String,
    val encryptedPayload: ByteArray,
    val retryCount: Int = 0,
    val createdAt: Long = System.currentTimeMillis(),
    val expiresAt: Long = System.currentTimeMillis() + 86_400_000L
)

@Entity(
    tableName = "couriers",
    indices = [Index(value = ["dailyHmacTagHex"]), Index(value = ["expiresAt"])]
)
data class CourierEntity(
    @PrimaryKey val packetId: String,
    val dailyHmacTagHex: String,
    val payload: ByteArray,
    val remainingCopies: Int,
    val createdAt: Long = System.currentTimeMillis(),
    val expiresAt: Long = System.currentTimeMillis() + 21_600_000L
)

@Entity(
    tableName = "gossip_cache",
    indices = [Index(value = ["expiresAt"])]
)
data class GossipCacheEntity(
    @PrimaryKey val packetId: String,
    val payload: ByteArray,
    val createdAt: Long = System.currentTimeMillis(),
    val expiresAt: Long = System.currentTimeMillis() + 21_600_000L
)
