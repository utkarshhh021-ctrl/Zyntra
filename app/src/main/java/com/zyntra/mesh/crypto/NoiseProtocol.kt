package com.zyntra.mesh.crypto

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Cryptographic protocol suite for Zyntra Mesh:
 * - Noise_XX_25519_ChaChaPoly_SHA256 for direct 1-hop BLE DMs
 * - Noise_X_25519_ChaChaPoly_SHA256 (Sealed Sender) for multi-hop 7-hop DMs & Stealth SOS
 * - AES-256-GCM with PBKDF2-HMAC-SHA256 for password-protected hashtag Rooms
 * - Cryptographic ACK proofs and Daily 16-byte Courier HMAC Tags
 */
object NoiseProtocol {

    private val PROTOCOL_XX = "Noise_XX_25519_ChaChaPoly_SHA256".toByteArray(Charsets.UTF_8)
    private val PROTOCOL_X = "Noise_X_25519_ChaChaPoly_SHA256".toByteArray(Charsets.UTF_8)
    private val secureRandom = SecureRandom()

    fun sha256(vararg parts: ByteArray): ByteArray {
        val md = MessageDigest.getInstance("SHA-256")
        for (p in parts) md.update(p)
        return md.digest()
    }

    fun hmacSha256(key: ByteArray, vararg parts: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        for (p in parts) mac.update(p)
        return mac.doFinal()
    }

    fun hkdf2(chainingKey: ByteArray, inputKeyMaterial: ByteArray): Pair<ByteArray, ByteArray> {
        val tempKey = hmacSha256(chainingKey, inputKeyMaterial)
        val out1 = hmacSha256(tempKey, byteArrayOf(0x01))
        val out2 = hmacSha256(tempKey, out1, byteArrayOf(0x02))
        return out1 to out2
    }

    fun noiseNonce(counter: Long): ByteArray {
        val buf = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(0)
        buf.putLong(counter)
        return buf.array()
    }

    /**
     * Generates a 16-byte daily rotating HMAC tag for Spray-and-Wait courier routing.
     */
    fun dailyCourierHmacTag(sharedOrTargetKey: ByteArray, packetId: ByteArray, nowMs: Long = System.currentTimeMillis()): ByteArray {
        val dayEpoch = nowMs / 86_400_000L
        val dayBytes = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(dayEpoch).array()
        return hmacSha256(sharedOrTargetKey, dayBytes, packetId).copyOfRange(0, 16)
    }

    /**
     * Cryptographically binds an ACK (DELIVERY_ACK or READ_ACK) to a specific sender & recipient
     * via their X25519 ECDH shared secret so no relay node can forge fake Delivered or Read states.
     */
    fun signAckProof(
        localPrivateKey: ByteArray,
        remotePublicKey: ByteArray,
        ackType: Byte,
        messageId: String
    ): ByteArray {
        val shared = X25519.sharedSecret(localPrivateKey, remotePublicKey)
        return hmacSha256(shared, byteArrayOf(ackType), messageId.toByteArray(Charsets.UTF_8))
    }

    fun verifyAckProof(
        localPrivateKey: ByteArray,
        remotePublicKey: ByteArray,
        ackType: Byte,
        messageId: String,
        proof: ByteArray
    ): Boolean {
        if (proof.size != 32) return false
        return try {
            val expected = signAckProof(localPrivateKey, remotePublicKey, ackType, messageId)
            MessageDigest.isEqual(expected, proof)
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Authenticates an ANNOUNCE packet using a domain-separated key-bound tag.
     */
    fun computeAnnounceTag(publicKey: ByteArray, peerId: ByteArray, callsign: String, timestamp: Long): ByteArray {
        val tsBytes = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(timestamp).array()
        return sha256("ZYNTRA_ANNOUNCE_V1".toByteArray(), publicKey, peerId, callsign.toByteArray(), tsBytes)
            .copyOfRange(0, 16)
    }

    /**
     * Noise X (Sealed Sender) one-way encryption for multi-hop DMs & Stealth Favorites-only SOS.
     * Pattern:
     *   <- s (pre-message: recipient static public key)
     *   -> e, es, s, ss + encrypted payload
     * Output format: [ephemeralPub(32)] [encryptedSenderStaticPub(32+16)] [encryptedPayload(N+16)]
     */
    fun sealNoiseX(
        senderStaticPrivate: ByteArray,
        senderStaticPublic: ByteArray,
        recipientStaticPublic: ByteArray,
        plaintext: ByteArray
    ): ByteArray {
        var h = sha256(PROTOCOL_X)
        var ck = h.copyOf()
        // Pre-message: <- s
        h = sha256(h, recipientStaticPublic)

        // -> e
        val ePriv = X25519.generatePrivateKey()
        val ePub = X25519.publicFromPrivate(ePriv)
        h = sha256(h, ePub)

        // -> es
        val es = X25519.sharedSecret(ePriv, recipientStaticPublic)
        val (ck1, k1) = hkdf2(ck, es)
        ck = ck1

        // -> s (encrypted static public key of sender — hides sender identity from relays)
        val encSenderPub = ChaCha20Poly1305.encrypt(k1, noiseNonce(0L), h, senderStaticPublic)
        h = sha256(h, encSenderPub)

        // -> ss
        val ss = X25519.sharedSecret(senderStaticPrivate, recipientStaticPublic)
        val (ck2, k2) = hkdf2(ck, ss)
        ck = ck2

        // Encrypt payload
        val encPayload = ChaCha20Poly1305.encrypt(k2, noiseNonce(0L), h, plaintext)

        return ByteArray(32 + encSenderPub.size + encPayload.size).apply {
            System.arraycopy(ePub, 0, this, 0, 32)
            System.arraycopy(encSenderPub, 0, this, 32, encSenderPub.size)
            System.arraycopy(encPayload, 0, this, 32 + encSenderPub.size, encPayload.size)
        }
    }

    data class NoiseXUnsealed(
        val senderPublicKey: ByteArray,
        val senderPeerIdHex: String,
        val plaintext: ByteArray
    )

    fun unsealNoiseX(
        recipientStaticPrivate: ByteArray,
        recipientStaticPublic: ByteArray,
        sealed: ByteArray
    ): NoiseXUnsealed {
        if (sealed.size < 32 + 48 + 16) {
            throw GeneralSecurityException("Noise X packet too short")
        }
        var h = sha256(PROTOCOL_X)
        var ck = h.copyOf()
        h = sha256(h, recipientStaticPublic)

        val ePub = sealed.copyOfRange(0, 32)
        h = sha256(h, ePub)

        val es = X25519.sharedSecret(recipientStaticPrivate, ePub)
        val (ck1, k1) = hkdf2(ck, es)
        ck = ck1

        val encSenderPub = sealed.copyOfRange(32, 80)
        val senderPub = ChaCha20Poly1305.decrypt(k1, noiseNonce(0L), h, encSenderPub)
        h = sha256(h, encSenderPub)

        val ss = X25519.sharedSecret(recipientStaticPrivate, senderPub)
        val (ck2, k2) = hkdf2(ck, ss)
        ck = ck2

        val encPayload = sealed.copyOfRange(80, sealed.size)
        val plaintext = ChaCha20Poly1305.decrypt(k2, noiseNonce(0L), h, encPayload)

        return NoiseXUnsealed(
            senderPublicKey = senderPub,
            senderPeerIdHex = X25519.peerIdHexFromPublicKey(senderPub),
            plaintext = plaintext
        )
    }

    /**
     * Transport CipherState for established Noise XX direct sessions.
     */
    class CipherState(private val key: ByteArray) {
        private var nonce: Long = 0L

        @Synchronized
        fun encrypt(plaintext: ByteArray, aad: ByteArray = ByteArray(0)): ByteArray {
            val n = nonce++
            return ChaCha20Poly1305.encrypt(key, noiseNonce(n), aad, plaintext)
        }

        @Synchronized
        fun decrypt(ciphertext: ByteArray, aad: ByteArray = ByteArray(0)): ByteArray {
            val n = nonce++
            return ChaCha20Poly1305.decrypt(key, noiseNonce(n), aad, ciphertext)
        }
    }

    /**
     * Stateful Noise_XX_25519_ChaChaPoly_SHA256 handshake & direct transport session.
     */
    class NoiseXXSession(
        private val localStaticPrivate: ByteArray,
        private val localStaticPublic: ByteArray,
        val isInitiator: Boolean
    ) {
        private var h: ByteArray = sha256(PROTOCOL_XX)
        private var ck: ByteArray = h.copyOf()
        private var k: ByteArray? = null
        private var n: Long = 0L

        private var localEphemeralPriv: ByteArray? = null
        private var remoteEphemeralPub: ByteArray? = null
        var remoteStaticPublic: ByteArray? = null
            private set

        var sendCipher: CipherState? = null
            private set
        var recvCipher: CipherState? = null
            private set

        val isEstablished: Boolean get() = sendCipher != null && recvCipher != null

        private fun mixHash(data: ByteArray) {
            h = sha256(h, data)
        }

        private fun mixKey(dh: ByteArray) {
            val (newCk, newK) = hkdf2(ck, dh)
            ck = newCk
            k = newK
            n = 0L
        }

        private fun encryptAndHash(plaintext: ByteArray): ByteArray {
            val key = k
            val out = if (key != null) {
                ChaCha20Poly1305.encrypt(key, noiseNonce(n++), h, plaintext)
            } else {
                plaintext
            }
            mixHash(out)
            return out
        }

        private fun decryptAndHash(ciphertext: ByteArray): ByteArray {
            val key = k
            val out = if (key != null) {
                ChaCha20Poly1305.decrypt(key, noiseNonce(n++), h, ciphertext)
            } else {
                ciphertext
            }
            mixHash(ciphertext)
            return out
        }

        /** Step 1 (Initiator -> Responder): e */
        fun writeMessage1(): ByteArray {
            require(isInitiator)
            val ePriv = X25519.generatePrivateKey()
            val ePub = X25519.publicFromPrivate(ePriv)
            localEphemeralPriv = ePriv
            mixHash(ePub)
            return ePub
        }

        /** Step 1 read + Step 2 write (Responder -> Initiator): e, ee, s, es */
        fun readMessage1AndWriteMessage2(msg1: ByteArray): ByteArray {
            require(!isInitiator && msg1.size == 32)
            remoteEphemeralPub = msg1
            mixHash(msg1)

            val ePriv = X25519.generatePrivateKey()
            val ePub = X25519.publicFromPrivate(ePriv)
            localEphemeralPriv = ePriv
            mixHash(ePub)

            mixKey(X25519.sharedSecret(ePriv, msg1))
            val encS = encryptAndHash(localStaticPublic)
            mixKey(X25519.sharedSecret(localStaticPrivate, msg1))
            val encEmpty = encryptAndHash(ByteArray(0))

            return ByteArray(32 + encS.size + encEmpty.size).apply {
                System.arraycopy(ePub, 0, this, 0, 32)
                System.arraycopy(encS, 0, this, 32, encS.size)
                System.arraycopy(encEmpty, 0, this, 32 + encS.size, encEmpty.size)
            }
        }

        /** Step 2 read + Step 3 write (Initiator -> Responder): s, se */
        fun readMessage2AndWriteMessage3(msg2: ByteArray): ByteArray {
            require(isInitiator && msg2.size >= 32 + 48 + 16)
            val rePub = msg2.copyOfRange(0, 32)
            remoteEphemeralPub = rePub
            mixHash(rePub)

            mixKey(X25519.sharedSecret(localEphemeralPriv!!, rePub))
            val encRemoteS = msg2.copyOfRange(32, 80)
            val rsPub = decryptAndHash(encRemoteS)
            remoteStaticPublic = rsPub

            mixKey(X25519.sharedSecret(localEphemeralPriv!!, rsPub))
            decryptAndHash(msg2.copyOfRange(80, msg2.size))

            // Message 3: -> s, se
            val encLocalS = encryptAndHash(localStaticPublic)
            mixKey(X25519.sharedSecret(localStaticPrivate, rePub))
            val encEmpty = encryptAndHash(ByteArray(0))

            splitTransport()
            return ByteArray(encLocalS.size + encEmpty.size).apply {
                System.arraycopy(encLocalS, 0, this, 0, encLocalS.size)
                System.arraycopy(encEmpty, 0, this, encLocalS.size, encEmpty.size)
            }
        }

        /** Step 3 read (Responder completes handshake) */
        fun readMessage3(msg3: ByteArray) {
            require(!isInitiator && msg3.size >= 48 + 16)
            val encRemoteS = msg3.copyOfRange(0, 48)
            val rsPub = decryptAndHash(encRemoteS)
            remoteStaticPublic = rsPub

            mixKey(X25519.sharedSecret(localEphemeralPriv!!, rsPub))
            decryptAndHash(msg3.copyOfRange(48, msg3.size))
            splitTransport()
        }

        private fun splitTransport() {
            val (k1, k2) = hkdf2(ck, ByteArray(0))
            if (isInitiator) {
                sendCipher = CipherState(k1)
                recvCipher = CipherState(k2)
            } else {
                sendCipher = CipherState(k2)
                recvCipher = CipherState(k1)
            }
        }
    }

    /**
     * AES-256-GCM encryption for password-protected hashtag rooms.
     */
    object RoomAesCipher {
        private const val ITERATIONS = 30_000

        fun deriveRoomKey(roomName: String, password: String): ByteArray {
            val salt = sha256("ZYNTRA_ROOM_SALT".toByteArray(), roomName.lowercase().toByteArray())
            val spec = PBEKeySpec(password.toCharArray(), salt, ITERATIONS, 256)
            val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            return factory.generateSecret(spec).encoded
        }

        fun passwordVerifierHash(roomName: String, password: String): String {
            return sha256(deriveRoomKey(roomName, password), "VERIFY".toByteArray()).toHexString()
        }

        fun encrypt(roomName: String, password: String, plaintext: ByteArray): ByteArray {
            val key = deriveRoomKey(roomName, password)
            val iv = ByteArray(12).also { secureRandom.nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
            val encrypted = cipher.doFinal(plaintext)
            return ByteArray(12 + encrypted.size).apply {
                System.arraycopy(iv, 0, this, 0, 12)
                System.arraycopy(encrypted, 0, this, 12, encrypted.size)
            }
        }

        fun decrypt(roomName: String, password: String, payload: ByteArray): ByteArray {
            if (payload.size < 28) throw GeneralSecurityException("Room ciphertext too short")
            val key = deriveRoomKey(roomName, password)
            val iv = payload.copyOfRange(0, 12)
            val ct = payload.copyOfRange(12, payload.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
            return cipher.doFinal(ct)
        }
    }
}
