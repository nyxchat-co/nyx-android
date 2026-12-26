package com.nyx.nyxchat.data.gcall

import com.nyx.nyxchat.utils.Base64Url
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** The derivations of a call's secret against `docs/protocols/group-calls-vectors.json`, the file the iOS app checks too. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class GroupCallSecretsTest {

    private val vectors = JSONObject(File("../docs/protocols/group-calls-vectors.json").readText())
    private val secret = GroupCallSecrets.unhex(vectors.getString("secret_hex"))!!
    private val did = vectors.getString("group_did")

    @Test
    fun `every derivation matches the shared vectors`() {
        assertEquals(vectors.getString("join_token_hex"), GroupCallSecrets.hex(GroupCallSecrets.joinToken(secret)))
        assertEquals(vectors.getString("room"), GroupCallSecrets.room(secret))
        assertEquals(vectors.getString("pid_key_hex"), GroupCallSecrets.hex(GroupCallSecrets.pidKey(secret)))
        assertEquals(vectors.getString("ratchet_salt_hex"), GroupCallSecrets.hex(GroupCallSecrets.ratchetSalt(secret)))
        assertEquals(vectors.getString("room_auth"), GroupCallSecrets.roomAuth(GroupCallSecrets.joinToken(secret)))
        assertEquals(vectors.getJSONObject("data_channel").getString("dc_key_hex"), GroupCallSecrets.hex(GroupCallSecrets.dcKey(secret)))
        assertEquals(vectors.getString("pid"), GroupCallSecrets.pidOf(secret, GroupCallSecrets.unhex(vectors.getString("pid_nonce_hex"))!!, did))
    }

    @Test
    fun `the ring token and the verifier of a DID match the shared vector`() {
        val ring = vectors.getJSONObject("ring")
        val key = GroupCallSecrets.unhex(ring.getString("key_hex"))!!
        val did = ring.getString("did")

        assertEquals(ring.getString("token"), Base64Url.encode(GroupRingToken.of(key, did)))
        assertEquals(ring.getString("call_auth"), GroupRingToken.verifierOf(key, did))
    }

    @Test
    fun `a pid maps to exactly the member that made it, and a stranger's or damaged one to nobody`() {
        val roster = listOf("did:peer:2.A", did, "did:peer:2.C")
        val own = GroupCallSecrets.newPid(secret, did)
        val other = GroupCallSecrets.newPid(GroupCallSecrets.newSecret(), did)
        val flipped = own.dropLast(1) + if (own.last() == '0') '1' else '0'

        val found = listOf(own, other, flipped, "", "zz", own.dropLast(2)).map { GroupCallSecrets.memberOf(secret, it, roster) }

        assertEquals(listOf(did, null, null, null, null, null), found)
        assertNull("a member that left is not in the roster", GroupCallSecrets.memberOf(secret, own, roster - did))
    }

    @Test
    fun `a new pid is different at every join and a new secret has the right size`() {
        assertEquals(32, GroupCallSecrets.newPid(secret, did).length)
        assertNotEquals(GroupCallSecrets.newPid(secret, did), GroupCallSecrets.newPid(secret, did))
        assertEquals(GroupCallSecrets.SECRET_BYTES, GroupCallSecrets.newSecret().size)
        assertArrayEquals(secret, GroupCallSecrets.unhex(GroupCallSecrets.hex(secret)))
    }
}
