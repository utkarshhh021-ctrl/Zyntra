package com.zyntra.mesh.crypto

import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.GeneralSecurityException
import java.security.MessageDigest

/**
 * Pure Kotlin RFC 8439 ChaCha20-Poly1305 AEAD implementation compatible with Android 8-15 (API 24+).
 */
object ChaCha20Poly1305 {

    private val POLY_P: BigInteger = BigInteger.ONE.shiftLeft(130).subtract(BigInteger.valueOf(5))
    private val SIGMA = intArrayOf(0x61707865, 0x3320646e, 0x79622d32, 0x6b206574)

    fun encrypt(
        key: ByteArray,
        nonce: ByteArray,
        aad: ByteArray,
        plaintext: ByteArray
    ): ByteArray {
        require(key.size == 32) { "Key must be 32 bytes" }
        require(nonce.size == 12) { "Nonce must be 12 bytes" }

        val polyKey = chacha20Block(key, 0, nonce).copyOfRange(0, 32)
        val ciphertext = chacha20Xor(key, 1, nonce, plaintext)
        val macData = buildMacData(aad, ciphertext)
        val tag = poly1305Mac(polyKey, macData)

        return ByteArray(ciphertext.size + 16).apply {
            System.arraycopy(ciphertext, 0, this, 0, ciphertext.size)
            System.arraycopy(tag, 0, this, ciphertext.size, 16)
        }
    }

    fun decrypt(
        key: ByteArray,
        nonce: ByteArray,
        aad: ByteArray,
        ciphertextWithTag: ByteArray
    ): ByteArray {
        require(key.size == 32) { "Key must be 32 bytes" }
        require(nonce.size == 12) { "Nonce must be 12 bytes" }
        if (ciphertextWithTag.size < 16) {
            throw GeneralSecurityException("Ciphertext too short for Poly1305 tag")
        }

        val ctLen = ciphertextWithTag.size - 16
        val ciphertext = ciphertextWithTag.copyOfRange(0, ctLen)
        val providedTag = ciphertextWithTag.copyOfRange(ctLen, ciphertextWithTag.size)

        val polyKey = chacha20Block(key, 0, nonce).copyOfRange(0, 32)
        val macData = buildMacData(aad, ciphertext)
        val expectedTag = poly1305Mac(polyKey, macData)

        if (!MessageDigest.isEqual(providedTag, expectedTag)) {
            throw GeneralSecurityException("ChaCha20-Poly1305 authentication tag mismatch")
        }
        return chacha20Xor(key, 1, nonce, ciphertext)
    }

    private fun chacha20Xor(
        key: ByteArray,
        initialCounter: Int,
        nonce: ByteArray,
        input: ByteArray
    ): ByteArray {
        val output = ByteArray(input.size)
        var counter = initialCounter
        var offset = 0
        while (offset < input.size) {
            val keystream = chacha20Block(key, counter++, nonce)
            val blockLen = minOf(64, input.size - offset)
            for (i in 0 until blockLen) {
                output[offset + i] = (input[offset + i].toInt() xor keystream[i].toInt()).toByte()
            }
            offset += blockLen
        }
        return output
    }

    private fun chacha20Block(key: ByteArray, counter: Int, nonce: ByteArray): ByteArray {
        val state = IntArray(16)
        state[0] = SIGMA[0]
        state[1] = SIGMA[1]
        state[2] = SIGMA[2]
        state[3] = SIGMA[3]
        for (i in 0 until 8) {
            state[4 + i] = readLeInt(key, i * 4)
        }
        state[12] = counter
        state[13] = readLeInt(nonce, 0)
        state[14] = readLeInt(nonce, 4)
        state[15] = readLeInt(nonce, 8)

        val working = state.copyOf()
        repeat(10) {
            quarterRound(working, 0, 4, 8, 12)
            quarterRound(working, 1, 5, 9, 13)
            quarterRound(working, 2, 6, 10, 14)
            quarterRound(working, 3, 7, 11, 15)
            quarterRound(working, 0, 5, 10, 15)
            quarterRound(working, 1, 6, 11, 12)
            quarterRound(working, 2, 7, 8, 13)
            quarterRound(working, 3, 4, 9, 14)
        }

        val out = ByteArray(64)
        for (i in 0 until 16) {
            writeLeInt(out, i * 4, working[i] + state[i])
        }
        return out
    }

    private fun quarterRound(x: IntArray, a: Int, b: Int, c: Int, d: Int) {
        x[a] += x[b]; x[d] = (x[d] xor x[a]).rotateLeft(16)
        x[c] += x[d]; x[b] = (x[b] xor x[c]).rotateLeft(12)
        x[a] += x[b]; x[d] = (x[d] xor x[a]).rotateLeft(8)
        x[c] += x[d]; x[b] = (x[b] xor x[c]).rotateLeft(7)
    }

    private fun buildMacData(aad: ByteArray, ciphertext: ByteArray): ByteArray {
        val aadPad = (16 - (aad.size % 16)) % 16
        val ctPad = (16 - (ciphertext.size % 16)) % 16
        val buf = ByteBuffer.allocate(aad.size + aadPad + ciphertext.size + ctPad + 16)
            .order(ByteOrder.LITTLE_ENDIAN)
        buf.put(aad)
        if (aadPad > 0) buf.put(ByteArray(aadPad))
        buf.put(ciphertext)
        if (ctPad > 0) buf.put(ByteArray(ctPad))
        buf.putLong(aad.size.toLong())
        buf.putLong(ciphertext.size.toLong())
        return buf.array()
    }

    private fun poly1305Mac(otk: ByteArray, message: ByteArray): ByteArray {
        val rBytes = otk.copyOfRange(0, 16)
        rBytes[3] = (rBytes[3].toInt() and 15).toByte()
        rBytes[7] = (rBytes[7].toInt() and 15).toByte()
        rBytes[11] = (rBytes[11].toInt() and 15).toByte()
        rBytes[15] = (rBytes[15].toInt() and 15).toByte()
        rBytes[4] = (rBytes[4].toInt() and 252).toByte()
        rBytes[8] = (rBytes[8].toInt() and 252).toByte()
        rBytes[12] = (rBytes[12].toInt() and 252).toByte()

        val r = decodeLeUnsigned(rBytes)
        val s = decodeLeUnsigned(otk.copyOfRange(16, 32))

        var acc = BigInteger.ZERO
        var offset = 0
        while (offset < message.size) {
            val blockLen = minOf(16, message.size - offset)
            val block = ByteArray(blockLen + 1)
            System.arraycopy(message, offset, block, 0, blockLen)
            block[blockLen] = 1
            val n = decodeLeUnsigned(block)
            acc = acc.add(n).multiply(r).mod(POLY_P)
            offset += blockLen
        }

        acc = acc.add(s)
        return encodeLe16(acc)
    }

    private fun decodeLeUnsigned(bytes: ByteArray): BigInteger {
        val rev = ByteArray(bytes.size)
        for (i in bytes.indices) rev[bytes.size - 1 - i] = bytes[i]
        return BigInteger(1, rev)
    }

    private fun encodeLe16(value: BigInteger): ByteArray {
        val be = value.toByteArray()
        val out = ByteArray(16)
        var idx = 0
        for (i in be.size - 1 downTo 0) {
            if (idx >= 16) break
            out[idx++] = be[i]
        }
        return out
    }

    private fun readLeInt(src: ByteArray, offset: Int): Int {
        return (src[offset].toInt() and 0xFF) or
            ((src[offset + 1].toInt() and 0xFF) shl 8) or
            ((src[offset + 2].toInt() and 0xFF) shl 16) or
            ((src[offset + 3].toInt() and 0xFF) shl 24)
    }

    private fun writeLeInt(dst: ByteArray, offset: Int, value: Int) {
        dst[offset] = (value and 0xFF).toByte()
        dst[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        dst[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        dst[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }
}
