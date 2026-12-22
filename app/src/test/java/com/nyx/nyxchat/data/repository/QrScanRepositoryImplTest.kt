package com.nyx.nyxchat.data.repository

import android.content.Context
import com.nyx.nyxchat.TEST_PEER_BUNDLE
import com.nyx.nyxchat.domain.model.Result
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Unit tests for [QrScanRepositoryImpl.validateConnectionCode].
 *
 * The scanned string is fed straight into DIDComm packing (the `did`) and echoed back to the
 * inviter (the `nonce`), so validation is the last point at which an arbitrary QR code can be
 * turned away. The previous rule — "at least 8 characters" — let any string through.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class QrScanRepositoryImplTest {

    // validateConnectionCode never touches the Context; a mock keeps the test off the framework.
    private val context: Context = mock()
    private val repository = QrScanRepositoryImpl(context)

    private val validDid = "did:peer:2.Ez6LSbysY2xFMRpGMhb7tFTLMpeuPRaqaWM8ecxnYuo1Ubg2M"
    private val validNonce = "9f86d081884c7d659a2feaa0c55ad015"
    private val validName = "Sara"

    private fun payload(
        did: String? = validDid,
        nonce: String? = validNonce,
        name: String? = validName,
        rk: JSONObject? = TEST_PEER_BUNDLE.inviteKeys().encoded(),
    ): String = JSONObject().apply {
        did?.let { put("did", it) }
        nonce?.let { put("nonce", it) }
        name?.let { put("name", it) }
        rk?.let { put("rk", it) }
    }.toString()

    private suspend fun validate(code: String): Boolean {
        val result = repository.validateConnectionCode(code)
        assertTrue("Validation should not error, was $result", result is Result.Success)
        return (result as Result.Success).data
    }

    @Test
    fun `should accept a well formed connection payload`() = runTest {
        assertTrue(validate(payload()))
    }

    @Test
    fun `should reject an uppercase hex nonce`() = runTest {
        // Nonces are generated lower-case and the nonce is the literal storage key for the
        // pending-connection record, so an upper-case variant would validate here and then never
        // resolve to a record.
        assertFalse(validate(payload(nonce = validNonce.uppercase())))
    }

    @Test
    fun `should reject a nonce that is not 32 hex characters`() = runTest {
        assertFalse("Too short", validate(payload(nonce = "9f86d081884c7d659a2feaa0c55ad01")))
        assertFalse("Too long", validate(payload(nonce = validNonce + "ab")))
        assertFalse("Non-hex", validate(payload(nonce = "9f86d081884c7d659a2feaa0c55ad0zz")))
        assertFalse("Missing", validate(payload(nonce = null)))
    }

    @Test
    fun `should reject a blank name`() = runTest {
        assertFalse(validate(payload(name = "   ")))
        assertFalse(validate(payload(name = null)))
    }

    @Test
    fun `should reject a name longer than the QR name limit`() = runTest {
        assertFalse(validate(payload(name = "n".repeat(65))))
    }

    @Test
    fun `should accept a name at the QR name limit`() = runTest {
        assertTrue(validate(payload(name = "n".repeat(64))))
    }

    @Test
    fun `should reject a JSON payload with the right shape but wrong fields`() = runTest {
        val decoy = JSONObject().apply {
            put("url", "https://example.com/join")
            put("token", "abcdefghijklmnop")
        }.toString()

        assertFalse(validate(decoy))
    }

    @Test
    fun `should return a success result rather than throwing on garbage input`() = runTest {
        val result = repository.validateConnectionCode("{ unbalanced json")

        assertTrue(result is Result.Success)
        assertEquals(false, (result as Result.Success).data)
    }

    @Test
    fun `a code without the ratchet keys is invalid`() = runTest {
        assertFalse(validate(payload(rk = null)))
    }

    @Test
    fun `a code whose ratchet keys are not what a code holds is invalid`() = runTest {
        val good = TEST_PEER_BUNDLE.inviteKeys().encoded()
        fun without(member: String) = JSONObject(good.toString()).also { it.remove(member) }
        assertFalse(validate(payload(rk = JSONObject(good.toString()).put("ik", "AAAA"))))
        assertFalse(validate(payload(rk = without("otk"))))
        assertFalse(validate(payload(rk = without("kh"))))
        assertFalse(validate(payload(rk = without("caps"))))
        assertFalse(validate(payload(rk = JSONObject(good.toString()).put("caps", 256))))
        // A version-1 code, and a whole bundle where a fingerprint belongs
        assertFalse(validate(payload(rk = JSONObject().put("ik", TEST_PEER_BUNDLE.encodedIk()).put("otk", TEST_PEER_BUNDLE.encodedOtk()))))
        assertFalse(validate(payload(rk = TEST_PEER_BUNDLE.encoded())))
    }

    @Test
    fun `should reject a DID that is not a peer DID, is only the prefix or is missing`() = runTest {
        assertFalse(validate(payload(did = "did:key:z6MkhaXgBZDvotDkL5257faiztiGiC2QtKLGpbnnEGta2doK")))
        assertFalse(validate(payload(did = "did:peer:")))
        assertFalse(validate(payload(did = null)))
    }

    @Test
    fun `should reject a code that is blank or not JSON`() = runTest {
        // The old length-only rule accepted a long scanned string
        assertFalse(validate("some-long-scanned-string"))
        assertFalse(validate(""))
    }
}
