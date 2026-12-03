package com.example

import com.zyntra.mesh.crypto.ChaCha20Poly1305
import com.zyntra.mesh.crypto.Lz4Codec
import com.zyntra.mesh.crypto.NoiseProtocol
import com.zyntra.mesh.crypto.X25519
import com.zyntra.mesh.crypto.toHexString
import com.zyntra.mesh.protocol.ChunkTransferAssembler
import com.zyntra.mesh.protocol.MeshConstants
import com.zyntra.mesh.protocol.MeshPacket
import com.zyntra.mesh.protocol.PacketFlags
import com.zyntra.mesh.protocol.PacketType
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ZyntraCryptoProtocolTest {

    @Test
    fun `x25519 key agreement and 8-byte peer id derivation`() {
        val alicePriv = X25519.generatePrivateKey()
        val alicePub = X25519.publicFromPrivate(alicePriv)
        val bobPriv = X25519.generatePrivateKey()
        val bobPub = X25519.publicFromPrivate(bobPriv)

        val sharedA = X25519.sharedSecret(alicePriv, bobPub)
        val sharedB = X25519.sharedSecret(bobPriv, alicePub)
        assertArrayEquals(sharedA, sharedB)

        val peerId = X25519.peerIdFromPublicKey(alicePub)
        assertEquals(8, peerId.size)
        assertEquals(16, X25519.peerIdHexFromPublicKey(alicePub).length)
    }

    @Test
    fun `chacha20 poly1305 aead roundtrip`() {
        val key = X25519.generatePrivateKey()
        val nonce = NoiseProtocol.noiseNonce(42L)
        val aad = "zyntra-mesh-aad".toByteArray()
        val plain = "Emergency mesh payload test 1234567890".toByteArray()

        val encrypted = ChaCha20Poly1305.encrypt(key, nonce, aad, plain)
        val decrypted = ChaCha20Poly1305.decrypt(key, nonce, aad, encrypted)
        assertArrayEquals(plain, decrypted)
    }

    @Test
    fun `noise xx handshake and transport encryption`() {
        val alicePriv = X25519.generatePrivateKey()
        val alicePub = X25519.publicFromPrivate(alicePriv)
        val bobPriv = X25519.generatePrivateKey()
        val bobPub = X25519.publicFromPrivate(bobPriv)

        val initiator = NoiseProtocol.NoiseXXSession(alicePriv, alicePub, isInitiator = true)
        val responder = NoiseProtocol.NoiseXXSession(bobPriv, bobPub, isInitiator = false)

        val m1 = initiator.writeMessage1()
        val m2 = responder.readMessage1AndWriteMessage2(m1)
        val m3 = initiator.readMessage2AndWriteMessage3(m2)
        responder.readMessage3(m3)

        assertTrue(initiator.isEstablished)
        assertTrue(responder.isEstablished)

        val msg = "Direct BLE Noise XX verified message".toByteArray()
        val ct = initiator.sendCipher!!.encrypt(msg)
        val pt = responder.recvCipher!!.decrypt(ct)
        assertArrayEquals(msg, pt)
    }

    @Test
    fun `noise x sealed sender multi-hop encryption and signed ack proof`() {
        val alicePriv = X25519.generatePrivateKey()
        val alicePub = X25519.publicFromPrivate(alicePriv)
        val bobPriv = X25519.generatePrivateKey()
        val bobPub = X25519.publicFromPrivate(bobPriv)

        val secretMsg = "Stealth multi-hop SOS via 7-hop BLE chain".toByteArray()
        val sealed = NoiseProtocol.sealNoiseX(alicePriv, alicePub, bobPub, secretMsg)
        val unsealed = NoiseProtocol.unsealNoiseX(bobPriv, bobPub, sealed)

        assertEquals(X25519.peerIdHexFromPublicKey(alicePub), unsealed.senderPeerIdHex)
        assertArrayEquals(secretMsg, unsealed.plaintext)

        // Signed Delivery ACK verification
        val proof = NoiseProtocol.signAckProof(bobPriv, alicePub, PacketType.DELIVERY_ACK.code, "msg_99")
        assertTrue(NoiseProtocol.verifyAckProof(alicePriv, bobPub, PacketType.DELIVERY_ACK.code, "msg_99", proof))
        assertFalse(NoiseProtocol.verifyAckProof(alicePriv, bobPub, PacketType.READ_ACK.code, "msg_99", proof))
    }

    @Test
    fun `room aes256 gcm and lz4 chunked media reassembly`() {
        val plain = "Sector 4 rescue rally point at north bridge".toByteArray()
        val enc = NoiseProtocol.RoomAesCipher.encrypt("#sector-4", "alpha99", plain)
        val dec = NoiseProtocol.RoomAesCipher.decrypt("#sector-4", "alpha99", enc)
        assertArrayEquals(plain, dec)

        // > 4 KB realistic Opus payload (incompressible audio frames) -> LZ4 + 469-byte chunked reassembly
        val simulatedOpus = ByteArray(12_000)
        java.util.Random(42L).nextBytes(simulatedOpus)
        val compressed = Lz4Codec.compress(simulatedOpus)
        val decompressed = Lz4Codec.decompress(compressed)
        assertArrayEquals(simulatedOpus, decompressed)

        // Also test LZ4 on highly repetitive text data
        val repetitive = "ZYNTRA_MESH_SOS_BEACON_DATA|".repeat(200).toByteArray()
        val repComp = Lz4Codec.compress(repetitive)
        assertTrue(repComp.size < repetitive.size / 4)
        assertArrayEquals(repetitive, Lz4Codec.decompress(repComp))

        val assembler = ChunkTransferAssembler()
        val tid = MeshPacket.newPacketId().toHexString()
        val chunks = assembler.splitIntoCompressedChunks(tid, mediaTypeCode = 1, rawPayload = simulatedOpus)
        assertTrue(chunks.size > 10)
        var assembled: ByteArray? = null
        for (chunk in chunks) {
            val res = assembler.acceptChunk(chunk)
            if (res.completedBytes != null) assembled = res.completedBytes
        }
        assertNotNull(assembled)
        assertArrayEquals(simulatedOpus, assembled)

        // MeshPacket wire encode/decode
        val pkt = MeshPacket(
            type = PacketType.SOS_BEACON,
            ttl = MeshConstants.DEFAULT_TTL,
            hopCount = 1,
            flags = PacketFlags.PRIORITY_SOS,
            packetId = MeshPacket.newPacketId(),
            originPeerId = X25519.peerIdFromPublicKey(X25519.publicFromPrivate(X25519.generatePrivateKey())),
            targetPeerId = MeshConstants.BROADCAST_PEER_ID,
            payload = plain
        )
        val decoded = MeshPacket.decode(pkt.encode())
        assertNotNull(decoded)
        assertEquals(pkt.packetIdHex, decoded!!.packetIdHex)
        assertArrayEquals(plain, decoded.payload)
    }
}
