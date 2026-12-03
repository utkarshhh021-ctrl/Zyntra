package com.zyntra.mesh.crypto

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pure Kotlin LZ4 Block Codec with a 4-byte uncompressed length prefix.
 * Provides fast, zero-dependency payload compression for BLE mesh text and chunked media.
 */
object Lz4Codec {

    private const val MIN_MATCH = 4
    private const val HASH_LOG = 12
    private const val HASH_SIZE = 1 shl HASH_LOG
    private const val MAX_DISTANCE = 65535
    private const val MAX_DECOMPRESSED_BYTES = 2 * 1024 * 1024

    fun compress(input: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(input.size + 16)
        val header = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(input.size).array()
        out.write(header)

        if (input.size < 13) {
            writeLiteralsOnly(out, input, 0, input.size)
            return out.toByteArray()
        }

        val hashTable = IntArray(HASH_SIZE) { -1 }
        var anchor = 0
        var pos = 0
        val limit = input.size - 5

        while (pos < limit) {
            val h = hash4(input, pos)
            val ref = hashTable[h]
            hashTable[h] = pos

            if (ref >= 0 && (pos - ref) <= MAX_DISTANCE && matches4(input, ref, pos)) {
                var matchLen = MIN_MATCH
                val maxMatch = input.size - pos - 5
                while (matchLen < maxMatch && input[ref + matchLen] == input[pos + matchLen]) {
                    matchLen++
                }

                val litLen = pos - anchor
                val tokenLit = minOf(litLen, 15)
                val tokenMatch = minOf(matchLen - MIN_MATCH, 15)
                out.write((tokenLit shl 4) or tokenMatch)

                if (litLen >= 15) writeLengthVarInt(out, litLen - 15)
                out.write(input, anchor, litLen)

                val offset = pos - ref
                out.write(offset and 0xFF)
                out.write((offset ushr 8) and 0xFF)

                if (matchLen - MIN_MATCH >= 15) {
                    writeLengthVarInt(out, matchLen - MIN_MATCH - 15)
                }

                pos += matchLen
                anchor = pos
            } else {
                pos++
            }
        }

        if (anchor < input.size) {
            writeLiteralsOnly(out, input, anchor, input.size - anchor)
        }
        return out.toByteArray()
    }

    fun decompress(compressed: ByteArray): ByteArray {
        require(compressed.size >= 4) { "Invalid LZ4 payload" }
        val expectedLen = ByteBuffer.wrap(compressed, 0, 4).order(ByteOrder.LITTLE_ENDIAN).int
        require(expectedLen in 0..MAX_DECOMPRESSED_BYTES) {
            "LZ4 uncompressed size out of safe bounds: $expectedLen"
        }
        if (expectedLen == 0) return ByteArray(0)

        val output = ByteArray(expectedLen)
        var inPos = 4
        var outPos = 0

        while (inPos < compressed.size) {
            val token = compressed[inPos++].toInt() and 0xFF
            var litLen = token ushr 4
            if (litLen == 15) {
                var extra: Int
                do {
                    extra = compressed[inPos++].toInt() and 0xFF
                    litLen += extra
                } while (extra == 255)
            }

            require(outPos + litLen <= expectedLen && inPos + litLen <= compressed.size) {
                "Corrupt LZ4 literal stream"
            }
            System.arraycopy(compressed, inPos, output, outPos, litLen)
            inPos += litLen
            outPos += litLen

            if (inPos >= compressed.size) break

            val offset = (compressed[inPos++].toInt() and 0xFF) or
                ((compressed[inPos++].toInt() and 0xFF) shl 8)
            require(offset in 1..outPos) { "Corrupt LZ4 match offset" }

            var matchLen = (token and 0x0F) + MIN_MATCH
            if ((token and 0x0F) == 15) {
                var extra: Int
                do {
                    extra = compressed[inPos++].toInt() and 0xFF
                    matchLen += extra
                } while (extra == 255)
            }

            require(outPos + matchLen <= expectedLen) { "Corrupt LZ4 match length" }
            var matchPos = outPos - offset
            for (i in 0 until matchLen) {
                output[outPos++] = output[matchPos++]
            }
        }

        return if (outPos == expectedLen) output else output.copyOf(outPos)
    }

    private fun writeLiteralsOnly(out: ByteArrayOutputStream, data: ByteArray, start: Int, len: Int) {
        val tokenLit = minOf(len, 15)
        out.write(tokenLit shl 4)
        if (len >= 15) writeLengthVarInt(out, len - 15)
        out.write(data, start, len)
    }

    private fun writeLengthVarInt(out: ByteArrayOutputStream, remaining: Int) {
        var r = remaining
        while (r >= 255) {
            out.write(255)
            r -= 255
        }
        out.write(r)
    }

    private fun hash4(data: ByteArray, pos: Int): Int {
        val v = (data[pos].toInt() and 0xFF) or
            ((data[pos + 1].toInt() and 0xFF) shl 8) or
            ((data[pos + 2].toInt() and 0xFF) shl 16) or
            ((data[pos + 3].toInt() and 0xFF) shl 24)
        return ((v * 2654435761L).toInt() ushr (32 - HASH_LOG)) and (HASH_SIZE - 1)
    }

    private fun matches4(data: ByteArray, a: Int, b: Int): Boolean {
        return data[a] == data[b] &&
            data[a + 1] == data[b + 1] &&
            data[a + 2] == data[b + 2] &&
            data[a + 3] == data[b + 3]
    }
}
