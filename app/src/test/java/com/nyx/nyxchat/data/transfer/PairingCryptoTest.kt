package com.nyx.nyxchat.data.transfer

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingCryptoTest {
    private val qr = "the-qr-string".toByteArray()
    private val sid = ByteArray(16) { it.toByte() }
    private val psk = ByteArray(16) { (it + 100).toByte() }

    @Test
    fun bothSidesDeriveTheSameKeyAndSas() {
        val old = PairingCrypto.generateKeyPair()
        val new = PairingCrypto.generateKeyPair()
        val transcript = PairingCrypto.transcript(qr, new.publicKey)
        val kOld = PairingCrypto.deriveSessionKey(old.privateKey, new.publicKey, sid, transcript)
        val kNew = PairingCrypto.deriveSessionKey(new.privateKey, old.publicKey, sid, transcript)
        assertEquals(32, kOld.size)
        assertArrayEquals(kOld, kNew)
        val sas = PairingCrypto.sas(kOld)
        assertEquals(sas, PairingCrypto.sas(kNew))
        assertTrue(Regex("\\d{6}").matches(sas))
        assertArrayEquals(PairingCrypto.confirmTag(kOld), PairingCrypto.confirmTag(kNew))
    }

    @Test
    fun transcriptIsQrBytesThenNewPublicKey() {
        val pk = ByteArray(32) { 9 }
        assertArrayEquals(qr + pk, PairingCrypto.transcript(qr, pk))
    }

    @Test
    fun proofVerifiesAndAWrongPskIsRefused() {
        val pk = PairingCrypto.generateKeyPair().publicKey
        val transcript = PairingCrypto.transcript(qr, pk)
        val proof = PairingCrypto.proof(psk, transcript)
        assertTrue(PairingCrypto.verifyProof(psk, transcript, proof))
        assertFalse(PairingCrypto.verifyProof(ByteArray(16) { 7 }, transcript, proof))
        assertFalse(PairingCrypto.verifyProof(psk, PairingCrypto.transcript(qr + 1, pk), proof))
        assertFalse(PairingCrypto.verifyProof(psk, transcript, proof.copyOf(31)))
        proof[0] = (proof[0].toInt() xor 1).toByte()
        assertFalse(PairingCrypto.verifyProof(psk, transcript, proof))
    }

    @Test
    fun aSubstitutedPublicKeyGivesDifferentSasOnEachSide() {
        val old = PairingCrypto.generateKeyPair()
        val new = PairingCrypto.generateKeyPair()
        val mitm = PairingCrypto.generateKeyPair()
        // The new phone talks to the attacker, who answers with its own key as the old phone's;
        // the attacker also relays a substituted pk_new to the old phone.
        val newSide = PairingCrypto.deriveSessionKey(new.privateKey, mitm.publicKey, sid, PairingCrypto.transcript(qr, new.publicKey))
        val oldSide = PairingCrypto.deriveSessionKey(old.privateKey, mitm.publicKey, sid, PairingCrypto.transcript(qr, mitm.publicKey))
        assertNotEquals(PairingCrypto.sas(newSide), PairingCrypto.sas(oldSide))
        assertFalse(PairingCrypto.constantTimeEquals(PairingCrypto.confirmTag(newSide), PairingCrypto.confirmTag(oldSide)))
    }

    private fun hex(h: String) = ByteArray(h.length / 2) { h.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    @Test
    fun everyLowOrderAndNonCanonicalPeerKeyIsRefused() {
        val me = PairingCrypto.generateKeyPair()
        val points = listOf(
            "0000000000000000000000000000000000000000000000000000000000000000", // order 4 (u = 0)
            "0100000000000000000000000000000000000000000000000000000000000000", // order 4 (u = 1)
            "e0eb7a7c3b41b8ae1656e3faf19fc46ada098deb9c32b1fd866205165f49b800", // order 8
            "5f9c95bca3508c24b1d0b1559c83ef5b04445cc4581c8e86d8224eddd09f1157", // order 8
            "ecffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f", // p - 1
            "edffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f", // p (non-canonical 0)
            "eeffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f", // p + 1 (non-canonical 1)
        )
        for (p in points) {
            val result = runCatching { PairingCrypto.deriveSessionKey(me.privateKey, hex(p), sid, qr) }
            assertTrue(p, result.isFailure)
        }
    }

    @Test
    fun archiveAndAckKeysAreDistinctFromEachOtherAndFromK() {
        val k = ByteArray(32) { it.toByte() }
        val archive = PairingCrypto.archiveKey(k)
        val ack = PairingCrypto.ackKey(k)
        assertEquals(32, archive.size)
        assertFalse(archive.contentEquals(k))
        assertFalse(archive.contentEquals(ack))
        assertFalse(PairingCrypto.ackTag(ack).contentEquals(PairingCrypto.confirmTag(k)))
    }

    @Test
    fun aLowOrderPeerKeyIsRefused() {
        val me = PairingCrypto.generateKeyPair()
        val zero = ByteArray(32)
        val result = runCatching { PairingCrypto.deriveSessionKey(me.privateKey, zero, sid, qr) }
        assertTrue(result.isFailure)
    }
}
