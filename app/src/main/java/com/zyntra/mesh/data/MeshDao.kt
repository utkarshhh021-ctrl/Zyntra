package com.zyntra.mesh.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface MeshDao {

    // --- Messages ---
    @Query(
        "SELECT * FROM messages WHERE channelType = :channelType AND channelKey = :channelKey " +
            "ORDER BY timestamp ASC"
    )
    fun observeMessages(channelType: String, channelKey: String): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages WHERE mediaType = 'SOS' ORDER BY timestamp DESC LIMIT 10")
    fun observeRecentSosMessages(): Flow<List<MessageEntity>>

    @Query("SELECT * FROM messages WHERE id = :id LIMIT 1")
    suspend fun getMessageById(id: String): MessageEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMessage(message: MessageEntity)

    @Query("UPDATE messages SET deliveryStatus = :status WHERE id = :messageId")
    suspend fun updateDeliveryStatus(messageId: String, status: String)

    /**
     * Clear Chat: clears ONLY messages in the specified conversation.
     * Never modifies identity keys, cached peers, or active mesh state.
     */
    @Query("DELETE FROM messages WHERE channelType = :channelType AND channelKey = :channelKey")
    suspend fun clearMessagesForChannel(channelType: String, channelKey: String)

    @Query("SELECT DISTINCT channelKey FROM messages WHERE channelType = 'DIRECT'")
    fun observeDirectThreadPeerIds(): Flow<List<String>>

    @Query("SELECT * FROM messages WHERE channelType = 'DIRECT' ORDER BY timestamp DESC")
    fun observeAllDirectMessages(): Flow<List<MessageEntity>>

    // --- Peers (strictly keyed by 8-byte Cryptographic Peer ID) ---
    @Query("SELECT * FROM peers ORDER BY isOnline DESC, isFavorite DESC, rssi DESC")
    fun observeAllPeers(): Flow<List<PeerEntity>>

    @Query("SELECT * FROM peers WHERE isOnline = 1 ORDER BY isFavorite DESC, rssi DESC")
    fun observeOnlinePeers(): Flow<List<PeerEntity>>

    @Query("SELECT * FROM peers WHERE peerId = :peerId LIMIT 1")
    suspend fun getPeerById(peerId: String): PeerEntity?

    @Query("SELECT * FROM peers WHERE isFavorite = 1")
    suspend fun getFavoritePeers(): List<PeerEntity>

    @Query("SELECT * FROM peers WHERE isOnline = 1")
    suspend fun getOnlinePeers(): List<PeerEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPeer(peer: PeerEntity)

    @Query("UPDATE peers SET isFavorite = :favorite WHERE peerId = :peerId")
    suspend fun setPeerFavorite(peerId: String, favorite: Boolean)

    @Query("UPDATE peers SET isVerifiedQr = :verified WHERE peerId = :peerId")
    suspend fun setPeerVerifiedQr(peerId: String, verified: Boolean)

    @Query("UPDATE peers SET isOnline = 0, isDirectLink = 0 WHERE isOnline = 1 AND lastSeenMs < :cutoffMs")
    suspend fun expireStalePeers(cutoffMs: Long): Int

    @Query("DELETE FROM peers WHERE isOnline = 0 AND isFavorite = 0 AND isVerifiedQr = 0 AND lastSeenMs < :purgeCutoffMs")
    suspend fun purgeOldOfflinePeers(purgeCutoffMs: Long): Int

    // --- Rooms ---
    @Query("SELECT * FROM rooms ORDER BY lastMessageAt DESC")
    fun observeRooms(): Flow<List<RoomEntity>>

    @Query("SELECT * FROM rooms WHERE roomName = :roomName LIMIT 1")
    suspend fun getRoom(roomName: String): RoomEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRoom(room: RoomEntity)

    @Query("DELETE FROM rooms WHERE roomName = :roomName")
    suspend fun deleteRoom(roomName: String)

    // --- Encrypted Outbox (100 msgs/peer, 24h TTL, max 8 retries) ---
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOutbox(entry: OutboxEntity)

    @Query("SELECT * FROM outbox WHERE targetPeerId = :peerId AND retryCount < 8 AND expiresAt > :nowMs ORDER BY createdAt ASC")
    suspend fun getPendingOutboxForPeer(peerId: String, nowMs: Long): List<OutboxEntity>

    @Query("SELECT * FROM outbox WHERE retryCount < 8 AND expiresAt > :nowMs ORDER BY createdAt ASC LIMIT 40")
    suspend fun getPendingOutboxBatch(nowMs: Long): List<OutboxEntity>

    @Query("UPDATE outbox SET retryCount = retryCount + 1 WHERE packetId = :packetId")
    suspend fun incrementOutboxRetry(packetId: String)

    @Query("DELETE FROM outbox WHERE packetId = :packetId")
    suspend fun deleteOutbox(packetId: String)

    @Query("DELETE FROM outbox WHERE expiresAt <= :nowMs OR retryCount >= 8")
    suspend fun pruneExpiredOutbox(nowMs: Long): Int

    @Query("SELECT COUNT(*) FROM outbox")
    fun observeOutboxCount(): Flow<Int>

    @Query(
        "DELETE FROM outbox WHERE packetId IN (" +
            "SELECT packetId FROM outbox WHERE targetPeerId = :peerId ORDER BY createdAt DESC LIMIT -1 OFFSET 100)"
    )
    suspend fun enforceOutboxCapForPeer(peerId: String)

    // --- Spray-and-Wait Couriers (40-slot pool, <=16 KiB, copies 4-8) ---
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCourier(entry: CourierEntity)

    @Query("SELECT * FROM couriers WHERE remainingCopies > 0 AND expiresAt > :nowMs ORDER BY createdAt DESC LIMIT 40")
    suspend fun getActiveCouriers(nowMs: Long): List<CourierEntity>

    @Query("UPDATE couriers SET remainingCopies = :copies WHERE packetId = :packetId")
    suspend fun updateCourierCopies(packetId: String, copies: Int)

    @Query("DELETE FROM couriers WHERE expiresAt <= :nowMs OR remainingCopies <= 0")
    suspend fun pruneExpiredCouriers(nowMs: Long): Int

    @Query("DELETE FROM couriers WHERE packetId NOT IN (SELECT packetId FROM couriers ORDER BY createdAt DESC LIMIT 40)")
    suspend fun enforceCourierPoolCap()

    @Query("SELECT COUNT(*) FROM couriers")
    fun observeCourierCount(): Flow<Int>

    // --- 15s Gossip Sync Cache (1,000 packets, 6h TTL) ---
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertGossip(entry: GossipCacheEntity)

    @Query("SELECT packetId FROM gossip_cache WHERE expiresAt > :nowMs ORDER BY createdAt DESC LIMIT 1000")
    suspend fun getGossipPacketIds(nowMs: Long): List<String>

    @Query("SELECT * FROM gossip_cache WHERE packetId = :packetId LIMIT 1")
    suspend fun getGossipById(packetId: String): GossipCacheEntity?

    @Query("DELETE FROM gossip_cache WHERE expiresAt <= :nowMs")
    suspend fun pruneExpiredGossip(nowMs: Long): Int

    @Query("DELETE FROM gossip_cache WHERE packetId NOT IN (SELECT packetId FROM gossip_cache ORDER BY createdAt DESC LIMIT 1000)")
    suspend fun enforceGossipCap()

    @Query("SELECT COUNT(*) FROM gossip_cache")
    fun observeGossipCount(): Flow<Int>

    // --- Panic Wipe ---
    @Query("DELETE FROM messages")
    suspend fun wipeAllMessages()

    @Query("DELETE FROM peers")
    suspend fun wipeAllPeers()

    @Query("DELETE FROM rooms")
    suspend fun wipeAllRooms()

    @Query("DELETE FROM outbox")
    suspend fun wipeAllOutbox()

    @Query("DELETE FROM couriers")
    suspend fun wipeAllCouriers()

    @Query("DELETE FROM gossip_cache")
    suspend fun wipeAllGossip()
}
