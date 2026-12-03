package com.zyntra.mesh.crypto

import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Pure Kotlin RFC 7748 X25519 Diffie-Hellman key agreement compatible with Android 8-15 (API 24+).
 * Identifies peers strictly by their 8-byte Cryptographic Peer ID: SHA-256(curve25519Pub)[0..7].
 */
object X25519 {

    private val P: BigInteger = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
    private val A24: BigInteger = BigInteger.valueOf(121665)
    private val BASE_POINT: ByteArray = ByteArray(32).apply { this[0] = 9 }
    private val secureRandom = SecureRandom()

    fun generatePrivateKey(): ByteArray {
        val key = ByteArray(32)
        secureRandom.nextBytes(key)
        return clampScalar(key)
    }

    fun clampScalar(scalar: ByteArray): ByteArray {
        require(scalar.size == 32) { "X25519 scalar must be 32 bytes" }
        val clamped = scalar.copyOf()
        clamped[0] = (clamped[0].toInt() and 248).toByte()
        clamped[31] = (clamped[31].toInt() and 127).toByte()
        clamped[31] = (clamped[31].toInt() or 64).toByte()
        return clamped
    }

    fun publicFromPrivate(privateKey: ByteArray): ByteArray {
        return scalarMult(privateKey, BASE_POINT)
    }

    fun sharedSecret(privateKey: ByteArray, peerPublicKey: ByteArray): ByteArray {
        require(privateKey.size == 32 && peerPublicKey.size == 32) {
            "X25519 keys must be 32 bytes"
        }
        val secret = scalarMult(privateKey, peerPublicKey)
        var nonZero = 0
        for (b in secret) nonZero = nonZero or (b.toInt() and 0xFF)
        require(nonZero != 0) { "Invalid low-order X25519 public key" }
        return secret
    }

    /**
     * Derives the canonical 8-byte Cryptographic Peer ID from a 32-byte Curve25519 public key.
     */
    fun peerIdFromPublicKey(publicKey: ByteArray): ByteArray {
        require(publicKey.size == 32) { "Public key must be 32 bytes" }
        val digest = MessageDigest.getInstance("SHA-256").digest(publicKey)
        return digest.copyOfRange(0, 8)
    }

    fun peerIdHexFromPublicKey(publicKey: ByteArray): String {
        return peerIdFromPublicKey(publicKey).toHexString()
    }

    fun fingerprintFromPublicKey(publicKey: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(publicKey)
        return (0 until 16 step 2).joinToString("-") { idx ->
            "%02X%02X".format(digest[idx].toInt() and 0xFF, digest[idx + 1].toInt() and 0xFF)
        }
    }

    private fun scalarMult(scalarBytes: ByteArray, uBytes: ByteArray): ByteArray {
        val k = decodeLittleEndian(clampScalar(scalarBytes))
        val uClean = uBytes.copyOf()
        uClean[31] = (uClean[31].toInt() and 127).toByte()
        val x1 = decodeLittleEndian(uClean).mod(P)

        var x2 = BigInteger.ONE
        var z2 = BigInteger.ZERO
        var x3 = x1
        var z3 = BigInteger.ONE
        var swap = 0

        for (t in 254 downTo 0) {
            val kt = if (k.testBit(t)) 1 else 0
            swap = swap xor kt
            if (swap != 0) {
                val tx = x2; x2 = x3; x3 = tx
                val tz = z2; z2 = z3; z3 = tz
            }
            swap = kt

            val a = x2.add(z2).mod(P)
            val aa = a.multiply(a).mod(P)
            val b = x2.subtract(z2).mod(P)
            val bb = b.multiply(b).mod(P)
            val e = aa.subtract(bb).mod(P)
            val c = x3.add(z3).mod(P)
            val d = x3.subtract(z3).mod(P)
            val da = d.multiply(a).mod(P)
            val cb = c.multiply(b).mod(P)

            val daPlusCb = da.add(cb).mod(P)
            val daMinusCb = da.subtract(cb).mod(P)
            x3 = daPlusCb.multiply(daPlusCb).mod(P)
            z3 = x1.multiply(daMinusCb.multiply(daMinusCb).mod(P)).mod(P)
            x2 = aa.multiply(bb).mod(P)
            z2 = e.multiply(aa.add(A24.multiply(e).mod(P)).mod(P)).mod(P)
        }

        if (swap != 0) {
            val tx = x2; x2 = x3; x3 = tx
            val tz = z2; z2 = z3; z3 = tz
        }

        val result = x2.multiply(z2.modInverse(P)).mod(P)
        return encodeLittleEndian(result)
    }

    private fun decodeLittleEndian(bytes: ByteArray): BigInteger {
        val reversed = ByteArray(bytes.size)
        for (i in bytes.indices) {
            reversed[bytes.size - 1 - i] = bytes[i]
        }
        return BigInteger(1, reversed)
    }

    private fun encodeLittleEndian(value: BigInteger): ByteArray {
        val bigEndian = value.toByteArray()
        val out = ByteArray(32)
        var outIndex = 0
        for (i in bigEndian.size - 1 downTo 0) {
            if (outIndex >= 32) break
            out[outIndex++] = bigEndian[i]
        }
        return out
    }
}

fun ByteArray.toHexString(): String {
    val chars = CharArray(size * 2)
    val digits = "0123456789abcdef"
    for (i in indices) {
        val v = this[i].toInt() and 0xFF
        chars[i * 2] = digits[v ushr 4]
        chars[i * 2 + 1] = digits[v and 0x0F]
    }
    return String(chars)
}

fun String.hexToByteArray(): ByteArray {
    val clean = trim().lowercase()
    require(clean.length % 2 == 0) { "Hex string must have even length" }
    val out = ByteArray(clean.length / 2)
    for (i in out.indices) {
        val hi = Character.digit(clean[i * 2], 16)
        val lo = Character.digit(clean[i * 2 + 1], 16)
        require(hi >= 0 && lo >= 0) { "Invalid hex character" }
        out[i] = ((hi shl 4) or lo).toByte()
    }
    return out
}
