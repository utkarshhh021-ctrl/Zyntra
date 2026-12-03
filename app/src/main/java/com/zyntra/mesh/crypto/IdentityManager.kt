package com.zyntra.mesh.crypto

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class LocalIdentity(
    val peerIdBytes: ByteArray,
    val peerIdHex: String,
    val privateKey: ByteArray,
    val publicKey: ByteArray,
    val publicKeyHex: String,
    val fingerprint: String
) {
    fun buildQrPayload(callsign: String): String {
        val safeCallsign = callsign.replace("|", "_").take(24)
        return "zyntra://v1/$peerIdHex/$publicKeyHex/$safeCallsign"
    }
}

/**
 * Manages the device's persistent X25519 identity keypair and 8-byte Cryptographic Peer ID.
 * Clear Chat NEVER touches this class; Panic Wipe destroys old keys and regenerates immediately.
 */
class IdentityManager(context: Context) {

    private val prefs: SharedPreferences = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _identity = MutableStateFlow(loadOrCreateIdentity())
    val identity: StateFlow<LocalIdentity> = _identity.asStateFlow()

    val current: LocalIdentity get() = _identity.value

    private fun loadOrCreateIdentity(): LocalIdentity {
        val storedPrivHex = prefs.getString(KEY_PRIVATE, null)
        val privBytes = if (storedPrivHex != null && storedPrivHex.length == 64) {
            runCatching { storedPrivHex.hexToByteArray() }.getOrNull()
        } else {
            null
        } ?: X25519.generatePrivateKey().also { fresh ->
            prefs.edit().putString(KEY_PRIVATE, fresh.toHexString()).apply()
        }

        val pubBytes = X25519.publicFromPrivate(privBytes)
        val peerIdBytes = X25519.peerIdFromPublicKey(pubBytes)
        return LocalIdentity(
            peerIdBytes = peerIdBytes,
            peerIdHex = peerIdBytes.toHexString(),
            privateKey = privBytes,
            publicKey = pubBytes,
            publicKeyHex = pubBytes.toHexString(),
            fingerprint = X25519.fingerprintFromPublicKey(pubBytes)
        )
    }

    /**
     * Zeroes existing key material and generates a brand-new Curve25519 identity immediately.
     */
    @Synchronized
    fun panicWipeAndRegenerate(): LocalIdentity {
        _identity.value.privateKey.fill(0)
        prefs.edit().clear().commit()
        val fresh = X25519.generatePrivateKey()
        prefs.edit().putString(KEY_PRIVATE, fresh.toHexString()).commit()
        val pubBytes = X25519.publicFromPrivate(fresh)
        val peerIdBytes = X25519.peerIdFromPublicKey(pubBytes)
        val next = LocalIdentity(
            peerIdBytes = peerIdBytes,
            peerIdHex = peerIdBytes.toHexString(),
            privateKey = fresh,
            publicKey = pubBytes,
            publicKeyHex = pubBytes.toHexString(),
            fingerprint = X25519.fingerprintFromPublicKey(pubBytes)
        )
        _identity.value = next
        return next
    }

    companion object {
        private const val PREFS_NAME = "zyntra_crypto_identity"
        private const val KEY_PRIVATE = "x25519_static_priv"

        data class ParsedQrPeer(
            val peerIdHex: String,
            val publicKeyHex: String,
            val callsign: String
        )

        fun parseQrPayload(raw: String): ParsedQrPeer? {
            val trimmed = raw.trim()
            if (!trimmed.startsWith("zyntra://v1/")) return null
            val parts = trimmed.removePrefix("zyntra://v1/").split("/")
            if (parts.size < 3) return null
            val peerId = parts[0].lowercase()
            val pubHex = parts[1].lowercase()
            val callsign = parts.drop(2).joinToString("/").ifBlank { "Node-${peerId.take(4).uppercase()}" }
            if (peerId.length != 16 || pubHex.length != 64) return null
            val pubBytes = runCatching { pubHex.hexToByteArray() }.getOrNull() ?: return null
            val derivedId = X25519.peerIdHexFromPublicKey(pubBytes)
            if (derivedId != peerId) return null
            return ParsedQrPeer(peerIdHex = peerId, publicKeyHex = pubHex, callsign = callsign)
        }
    }
}
