package com.nyx.nyxchat.data.local.database.mapper

import com.nyx.nyxchat.TEST_PEER_BUNDLE
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.local.database.entity.IncomingGroupInviteEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class GroupMapperTest {

    private fun entity(rk: String?) = IncomingGroupInviteEntity(
        id = "i",
        groupId = "g",
        inviterGroupDid = "did:peer:2.EzGroup",
        inviterPairwiseDid = "did:peer:2.EzPair",
        inviterName = "Alice",
        nonce = "n",
        receivedAt = 1L,
        status = "PENDING",
        rk = rk,
    )

    @Test
    fun `a stored bundle round-trips and anything but a whole bundle reads as none`() {
        val invite = GroupMapper.toIncomingDomainModel(entity(TEST_PEER_BUNDLE.encoded().toString()))
        assertEquals(TEST_PEER_BUNDLE, invite.bundle)
        assertEquals(TEST_PEER_BUNDLE.encoded().toString(), GroupMapper.toIncomingEntity(invite, "i").rk)

        val v1Dotted = "${TEST_PEER_BUNDLE.encodedIk()}.${TEST_PEER_BUNDLE.encodedOtk()}"
        val withoutKem = TEST_PEER_BUNDLE.encoded().also { it.remove("kem") }.toString()
        for (stored in listOf(null, v1Dotted, withoutKem, "{not json")) {
            assertNull(stored, GroupMapper.toIncomingDomainModel(entity(stored)).bundle)
        }
    }
}
