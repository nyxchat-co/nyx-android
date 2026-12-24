package com.nyx.nyxchat.domain.control

import com.nyx.nyxchat.utils.Base64Url
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Contact recognition against the shared vectors (`app/src/test/resources/contact_dedupe_fixture.json`, written by
 * `contact_dedupe_fixture_generator.py`); nyx-ios reads the same file.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class ContactDedupeFixtureTest {

    private val fixture = JSONObject(checkNotNull(javaClass.getResourceAsStream("/contact_dedupe_fixture.json")) { "fixture missing" }.use { String(it.readBytes(), Charsets.UTF_8) })

    private fun bytes(name: String): ByteArray = checkNotNull(Base64Url.decode(fixture.getString(name))) { name }

    @Test
    fun `should derive the tag from the pair, the code DID and the nonce, and bind all three`() {
        val did = fixture.getString("code_did")
        val nonce = fixture.getString("nonce")

        assertArrayEquals(bytes("tag"), ContactFingerprint.knownTag(bytes("pair"), did, nonce))
        assertArrayEquals(bytes("mend_tag"), ContactFingerprint.mendTag(bytes("pair"), did, nonce))
        assertArrayEquals(bytes("other_pair_tag"), ContactFingerprint.knownTag(bytes("other_pair"), did, nonce))
        assertArrayEquals(bytes("other_nonce_tag"), ContactFingerprint.knownTag(bytes("pair"), did, fixture.getString("other_nonce")))
    }

    @Test
    fun `should open the sealed set under the code's locator and find the real tag`() {
        val did = fixture.getString("code_did")
        val nonce = fixture.getString("nonce")
        val locator = KnownTagsBlob.locate(did, nonce)

        assertEquals(fixture.getString("blob_id"), locator.id)
        val set = checkNotNull(KnownTagsBlob.open(fixture.getString("blob"), locator))
        assertTrue(set.contains(bytes("tag")))
        assertFalse(set.contains(bytes("other_pair_tag")))
        assertNull(KnownTagsBlob.open(fixture.getString("blob"), KnownTagsBlob.locate(did, fixture.getString("other_nonce"))))
        assertEquals(KnownTags.BYTE_COUNT, bytes("known").size)
        assertTrue(checkNotNull(KnownTags.of(bytes("known"))).contains(bytes("tag")))
    }

    @Test
    fun `should seal the fixture set to the fixture blob and a built set to the size of a word code slot`() {
        val locator = KnownTagsBlob.locate(fixture.getString("code_did"), fixture.getString("nonce"))

        assertEquals(fixture.getString("blob"), KnownTagsBlob.seal(bytes("known"), locator, bytes("blob_nonce").copyOf(12)))

        val tag = ContactFingerprint.knownTag(bytes("pair"), "did:x", "n")
        val own = KnownTagsBlob.locate("did:x", "n")
        val blob = KnownTagsBlob.seal(KnownTags.build(listOf(tag)), own)
        assertEquals(4134, blob.length)
        assertTrue(KnownTagsBlob.open(blob, own)!!.contains(tag))
        val flipped = blob.drop(1) + if (blob.first() == 'A') "B" else "A"
        assertNull(KnownTagsBlob.open(flipped, own))
    }

    @Test
    fun `should build a set of exactly 512 tags however many chats there are`() {
        val tag = ByteArray(ContactFingerprint.TAG_BYTES) { 1 }

        assertEquals(KnownTags.BYTE_COUNT, KnownTags.build(emptyList()).size)
        assertEquals(KnownTags.BYTE_COUNT, KnownTags.build(List(700) { tag }).size)
        assertNull(KnownTags.of(ByteArray(KnownTags.BYTE_COUNT - 1)))
    }

    @Test
    fun `should derive the merge proof and the confirm proof the generator did`() {
        val pair = bytes("pair")
        val self = fixture.getString("did_new_self")
        val peer = fixture.getString("did_new_peer")
        val proof = bytes("merge_proof")

        assertArrayEquals(proof, ContactFingerprint.mergeProof(pair, self, peer))
        assertTrue(ContactFingerprint.isMergeProof(pair, self, peer, proof))
        assertFalse("swapped DIDs", ContactFingerprint.isMergeProof(pair, peer, self, proof))
        assertFalse("another pair", ContactFingerprint.isMergeProof(bytes("other_pair"), self, peer, proof))
        assertArrayEquals(bytes("confirm_proof"), ContactFingerprint.confirmProof(fixture.getString("nonce"), bytes("pair_fp_stand_in"), fixture.getString("code_did")))
    }

    @Test
    fun `should write a contact-merge frame the receiver reads back`() {
        val merge = ContactMerge("did:new-a", "did:new-b", bytes("merge_proof"))

        val frame = JSONObject(ContactMergeCodec.frameOf(merge, "did:old-a", "did:old-b"))
        val read = ContactMergeCodec.parse(frame.getJSONObject("body"))

        assertEquals(ContactMergeCodec.TYPE_CONTACT_MERGE, frame.getString("type"))
        assertNotNull(read)
        assertEquals("did:new-a", read!!.didNewSelf)
        assertEquals("did:new-b", read.didNewPeer)
        assertArrayEquals(merge.proof, read.proof)
        assertNull(ContactMergeCodec.parse(JSONObject().put("did_new_self", "x")))
    }
}
