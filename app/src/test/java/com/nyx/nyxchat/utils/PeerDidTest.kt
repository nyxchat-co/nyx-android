package com.nyx.nyxchat.utils

import com.nyx.nyxchat.BuildConfig
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.Base64

class PeerDidTest {

    private fun service(json: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(json.toByteArray())

    /**
     * A thread DID in did-peer 0.7.5's encoding (`create_peer_did`): `.V`/`.E` plus the multibase
     * key, then `.S` plus unpadded base64url of the short service, whose routing key is the
     * mediator's full DID (hundreds of characters, which is what makes the DID long).
     */
    private val minted = "did:peer:2.$PAIRWISE_KEYS.S" + service(
        """{"t":"dm","s":{"uri":"https://mediator.example.org","a":["didcomm/v2"],"r":["$MEDIATOR_DID"]}}""",
    )

    @Test
    fun `accepts an Android pairwise DID from the test fixtures`() {
        assertTrue(PeerDid.isWellFormed("did:peer:2.$PAIRWISE_KEYS"))
    }

    @Test
    fun `accepts the real FIXED_MEDIATOR_DID`() {
        // Its keys come V first, then E, then the service, unlike the pairwise fixture. CI builds
        // with a placeholder that is no did:peer:2 at all; only a real one is checked.
        assumeTrue(BuildConfig.FIXED_MEDIATOR_DID.startsWith("did:peer:2."))
        assertTrue(PeerDid.isWellFormed(BuildConfig.FIXED_MEDIATOR_DID))
    }

    @Test
    fun `accepts a thread DID in did-peer's encoding routed through the mediator`() {
        assertTrue(PeerDid.isWellFormed(MEDIATOR_DID))
        assertTrue(minted.contains(".SeyJ"))
        assertTrue("length ${minted.length}", minted.length in 300..PeerDid.MAX_CHARS)
        assertTrue(PeerDid.isWellFormed(minted))
    }

    @Test
    fun `refuses the malformed cases`() {
        val bad = listOf(
            "did:key:z6Mkabc",
            "did:peer:0z6Mkabc",
            "did:peer:2",
            "did:peer:2.Xz6LSabc",
            "did:peer:2.Ez6LS0OIl",
            "did:peer:2.Ez6LSabc xyz",
            "did:peer:2.Vz6MkhhbR6xu5hBbrFzSdwbUJ9Dn9bkTaL8n6fNPKKXbAkqYW",
            "did:peer:2.Ez6LSabc.S",
            "did:peer:2.Ez6LSabc.Sabc+/=",
            "did:peer:2.Ez6LS" + "a".repeat(2_048),
            "",
        )
        bad.forEach { assertFalse(it, PeerDid.isWellFormed(it)) }
    }

    private companion object {
        const val PAIRWISE_KEYS = "Ez6LSghwSE437wnDE1pt3X6hVDUQzSjsHzinpX3XFvMjRJ9u3.Vz6MkhhbR6xu5hBbrFzSdwbUJ9Dn9bkTaL8n6fNPKKXbAkqYW"
    }
}

/**
 * A mediator DID in the shape the real one has: V key, E key, then a DIDComm service. CI builds
 * with a placeholder FIXED_MEDIATOR_DID that is no did:peer:2, so tests that need one routed
 * through a mediator use this.
 */
internal const val MEDIATOR_DID =
    "did:peer:2.Vz6MkhhbR6xu5hBbrFzSdwbUJ9Dn9bkTaL8n6fNPKKXbAkqYW.Ez6LSghwSE437wnDE1pt3X6hVDUQzSjsHzinpX3XFvMjRJ9u3.SeyJ0IjoiZG0iLCJzIjp7InVyaSI6Imh0dHBzOi8vbWVkaWF0b3Iubnl4Y2hhdC5jbyIsImEiOlsiZGlkY29tbS92MiJdfX0"
