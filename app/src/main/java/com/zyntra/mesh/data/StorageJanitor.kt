package com.zyntra.mesh.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * Enforces safe local storage limits and prunes expired caches on the dedicated mesh dispatcher:
 * - Outbox: 24h TTL, max 8 retries, 100 msgs/peer
 * - Spray-and-Wait Couriers: 40-slot pool, 6h TTL
 * - Gossip Sync Cache: 1,000 packets, 6h TTL
 * - Media Files (Opus + WebP): strict 50 MiB cap with oldest-first eviction
 */
class StorageJanitor(
    private val context: Context,
    private val dao: MeshDao
) {

    private val _mediaBytesUsed = MutableStateFlow(0L)
    val mediaBytesUsed: StateFlow<Long> = _mediaBytesUsed.asStateFlow()

    val mediaDir: File
        get() = File(context.filesDir, "mesh_media").apply { if (!exists()) mkdirs() }

    suspend fun runMaintenanceCycle() {
        val now = System.currentTimeMillis()
        dao.pruneExpiredOutbox(now)
        dao.pruneExpiredCouriers(now)
        dao.enforceCourierPoolCap()
        dao.pruneExpiredGossip(now)
        dao.enforceGossipCap()
        dao.purgeOldOfflinePeers(now - OFFLINE_PEER_PURGE_MS)
        enforceMediaCap()
    }

    fun enforceMediaCap() {
        val dir = mediaDir
        val files = dir.listFiles()?.filter { it.isFile }?.sortedBy { it.lastModified() } ?: emptyList()
        var total = files.sumOf { it.length() }
        if (total > MAX_MEDIA_BYTES) {
            for (file in files) {
                if (total <= MAX_MEDIA_BYTES) break
                val len = file.length()
                if (file.delete()) {
                    total -= len
                }
            }
        }
        _mediaBytesUsed.value = total.coerceAtLeast(0L)
    }

    fun wipeAllMediaFiles() {
        mediaDir.listFiles()?.forEach { it.delete() }
        File(context.cacheDir, "shared_apk").deleteRecursively()
        _mediaBytesUsed.value = 0L
    }

    companion object {
        const val MAX_MEDIA_BYTES: Long = 50L * 1024L * 1024L // 50 MiB cap
        private const val OFFLINE_PEER_PURGE_MS: Long = 24L * 60L * 60L * 1000L
    }
}
