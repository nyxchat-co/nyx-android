package com.nyx.nyxchat.domain.control

import com.nyx.nyxchat.domain.model.ReplyToCodec
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.security.MessageDigest
import java.util.Base64

/**
 * The control-frame codecs against the shared vectors (`app/src/test/resources/control_frames_fixture.json`,
 * written by `control_frames_fixture_generator.py` with hashlib and hmac alone, and described in
 * `docs/protocols/whistles.md`, "Messages, receipts and the ratchet"). Android and iOS read the same file byte for byte.
 *
 * Runs under Robolectric for Android's `org.json`, the parser the inbound handlers hand a frame over in.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class ControlFramesFixtureTest {

    private val text: String = checkNotNull(javaClass.getResourceAsStream("/$RESOURCE")) { "$RESOURCE missing" }.use { String(it.readBytes(), Charsets.UTF_8) }
    private val fixture = JSONObject(text)

    @Test
    fun `should pin the fixture bytes`() {
        val sha = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

        assertEquals("the fixture changed: update the pin here and in docs/protocols/whistles.md, and the iOS copy", FIXTURE_SHA256, sha)
    }

    @Test
    fun `should derive the fingerprints, digits and link the generator did`() {
        val case = fixture.getJSONArray("fingerprints").getJSONObject(0)
        val a = case.getString("did_a")
        val b = case.getString("did_b")

        assertEquals(case.getString("fp_a"), hex(ContactFingerprint.fp(a)))
        assertEquals(case.getString("fp_b"), hex(ContactFingerprint.fp(b)))
        assertEquals(case.getString("pair_fp"), hex(ContactFingerprint.pairFp(a, b)))
        assertEquals("pair_fp does not depend on the order", case.getString("pair_fp"), hex(ContactFingerprint.pairFp(b, a)))
        assertEquals(case.getString("digits"), ContactFingerprint.digits(a, b))
        assertEquals("the digits read the same on both sides", case.getString("digits"), ContactFingerprint.digits(b, a))
        assertEquals(60, ContactFingerprint.digits(a, b).length)
        assertEquals(case.getString("link_payload_a_b"), ContactFingerprint.linkPayload(a, b))
        assertEquals("the link is oriented", case.getString("link_payload_b_a"), ContactFingerprint.linkPayload(b, a))
    }

    @Test
    fun `should derive the confirm proof the generator did`() {
        val v = fixture.getJSONObject("verification")
        val nonce = v.getString("nonce")
        val pair = ContactFingerprint.pairFp(v.getString("did_a"), v.getString("did_b"))
        val other = ContactFingerprint.pairFp(v.getString("did_a"), "did:peer:2.Ez6LSCarolKeyAgreement.Vz6MkCarolSigning")
        val scanDid = v.getString("scan_did")

        assertEquals(v.getString("confirm_proof"), b64(ContactFingerprint.confirmProof(nonce, pair, scanDid)))
        assertEquals(v.getString("other_pair_confirm_proof"), b64(ContactFingerprint.confirmProof(nonce, other, scanDid)))
        assertEquals(v.getString("other_scan_did_confirm_proof"), b64(ContactFingerprint.confirmProof(nonce, pair, v.getString("other_scan_did"))))
        assertTrue(ContactFingerprint.isConfirmProof(nonce, pair, scanDid, ContactFingerprint.confirmProof(nonce, pair, scanDid)))
        assertFalse("a proof of another pair", ContactFingerprint.isConfirmProof(nonce, pair, scanDid, ContactFingerprint.confirmProof(nonce, other, scanDid)))
        assertFalse("a proof under another nonce", ContactFingerprint.isConfirmProof("another-nonce", pair, scanDid, ContactFingerprint.confirmProof(nonce, pair, scanDid)))
        assertFalse(
            "a proof of the nonce and the pair for another scan's DID",
            ContactFingerprint.isConfirmProof(nonce, pair, scanDid, ContactFingerprint.confirmProof(nonce, pair, v.getString("other_scan_did"))),
        )
        assertFalse("a blank nonce is no key", ContactFingerprint.isConfirmProof(" ", pair, scanDid, ByteArray(ContactFingerprint.PROOF_BYTES)))
        assertFalse("a blank code DID binds nothing", ContactFingerprint.isConfirmProof(nonce, pair, "", ByteArray(ContactFingerprint.PROOF_BYTES)))
    }

    @Test
    fun `should accept and refuse the emoji the fixture lists`() {
        val emoji = fixture.getJSONObject("emoji")
        for (value in strings(emoji.getJSONArray("valid"))) assertTrue("valid: ${value.codePoints().toArray().toList()}", EmojiRules.isValid(value))
        for (value in strings(emoji.getJSONArray("invalid"))) assertFalse("invalid: ${value.codePoints().toArray().toList()}", EmojiRules.isValid(value))
    }

    @Test
    fun `should read every frame to the verdict the fixture states`() {
        val frames = fixture.getJSONArray("frames")
        for (i in 0 until frames.length()) {
            val case = frames.getJSONObject(i)
            val name = case.getString("name")
            val body = case.getJSONObject("body")
            val expect = case.optJSONObject("expect")
            val valid = case.getBoolean("valid")

            when (case.getString("type")) {
                ChatTimerCodec.TYPE_CHAT_TIMER -> {
                    val timer = ChatTimerCodec.ofFrame(body)
                    assertEquals(name, valid, timer != null)
                    if (expect != null) assertEquals(name, ChatTimer(expect.getInt("secs"), expect.getLong("rev")), timer)
                }
                ReactionCodec.TYPE_REACTION -> {
                    val frame = ReactionCodec.parse(body)
                    assertEquals(name, valid, frame != null)
                    if (expect != null) {
                        assertEquals(name, expect.getString("id"), frame?.targetId)
                        assertEquals(name, expect.getString("from"), frame?.targetSender)
                        assertEquals(name, if (expect.isNull("emoji")) null else expect.getString("emoji"), frame?.emoji)
                        assertEquals(name, expect.getLong("at"), frame?.at)
                    }
                }
                PinCodec.TYPE_PIN -> {
                    val frame = PinCodec.parse(body)
                    assertEquals(name, valid, frame != null)
                    if (expect != null) {
                        assertEquals(name, expect.getString("id"), frame?.targetId)
                        assertEquals(name, expect.getString("from"), frame?.targetSender)
                        assertEquals(name, expect.getBoolean("pin"), frame?.pin)
                        assertEquals(name, expect.getLong("until"), frame?.until)
                        assertEquals(name, expect.getLong("at"), frame?.at)
                    }
                }
                MessageEditCodec.TYPE_MESSAGE_EDIT -> {
                    val frame = MessageEditCodec.parse(body)
                    assertEquals(name, valid, frame != null)
                    if (expect != null) {
                        assertEquals(name, expect.getString("id"), frame?.id)
                        assertEquals(name, expect.getLong("at"), frame?.at)
                        assertEquals(name, expect.getString("text"), frame?.text)
                    }
                }
                MessageDeleteCodec.TYPE_MESSAGE_DELETE -> {
                    val ids = MessageDeleteCodec.parse(body)
                    assertEquals(name, valid, ids != null)
                    if (expect != null) assertEquals(name, strings(expect.getJSONArray("ids")), ids)
                }
                ContactConfirmCodec.TYPE_CONTACT_CONFIRM -> {
                    val proof = ContactConfirmCodec.parse(body)
                    assertEquals(name, valid, proof != null)
                    if (expect != null) assertArrayEquals(name, Base64.getUrlDecoder().decode(expect.getString("proof")), proof)
                }
                else -> error("$name: a frame type this test does not know")
            }
        }
        assertNotNull(frames)
    }

    @Test
    fun `should send every message-delete the fixture lists as the frame the receiver reads back`() {
        val frames = fixture.getJSONArray("frames")
        var checked = 0
        for (i in 0 until frames.length()) {
            val case = frames.getJSONObject(i)
            if (case.getString("type") != MessageDeleteCodec.TYPE_MESSAGE_DELETE || !case.getBoolean("valid")) continue
            val ids = strings(case.getJSONObject("expect").getJSONArray("ids"))

            val sent = JSONObject(MessageDeleteCodec.frameOf(ids, "did:key:zFrom", "did:key:zTo", id = "frame-$i"))

            assertEquals(MessageDeleteCodec.TYPE_MESSAGE_DELETE, sent.getString("type"))
            assertEquals("frame-$i", sent.getString("id"))
            assertEquals("did:key:zFrom", sent.getString("from"))
            assertEquals("did:key:zTo", sent.getJSONArray("to").getString(0))
            assertEquals("the body holds the ids and nothing else", 1, sent.getJSONObject("body").length())
            assertEquals(case.getString("name"), ids, MessageDeleteCodec.parse(sent.getJSONObject("body")))
            checked++
        }
        assertTrue("the fixture lists valid message-delete frames", checked >= 6)
    }

    @Test
    fun `should refuse to write a message-delete of no ids or more than the cap`() {
        assertThrows(IllegalArgumentException::class.java) { MessageDeleteCodec.frameOf(emptyList(), "a", "b") }
        assertThrows(IllegalArgumentException::class.java) { MessageDeleteCodec.frameOf((0..MessageDeleteCodec.MAX_IDS).map { "id-$it" }, "a", "b") }
    }

    @Test
    fun `should read the timer of a message as the fixture says`() {
        val cases = fixture.getJSONArray("message_timer")
        for (i in 0 until cases.length()) {
            val case = cases.getJSONObject(i)

            assertEquals(case.getString("name"), timerOf(case.optJSONObject("expect")), ChatTimerCodec.ofMessage(case.get("member")))
        }
    }

    @Test
    fun `should read the timer of a group invite as the fixture says`() {
        val cases = fixture.getJSONArray("invite_timer")
        for (i in 0 until cases.length()) {
            val case = cases.getJSONObject(i)

            assertEquals(case.getString("name"), timerOf(case.optJSONObject("expect")), ChatTimerCodec.ofInvite(case.get("member")))
        }
    }

    @Test
    fun `should send every chat-timer the fixture lists as the frame the receiver reads back`() {
        val frames = fixture.getJSONArray("frames")
        var checked = 0
        for (i in 0 until frames.length()) {
            val frame = frames.getJSONObject(i)
            if (frame.getString("type") != ChatTimerCodec.TYPE_CHAT_TIMER || !frame.getBoolean("valid")) continue
            val expected = timerOf(frame.getJSONObject("expect"))!!

            val sent = JSONObject(ChatTimerCodec.frameOf(expected, "did:key:zFrom", "did:key:zTo", id = "frame-$i"))

            assertEquals(frame.getString("name"), ChatTimerCodec.TYPE_CHAT_TIMER, sent.getString("type"))
            val body = sent.getJSONObject("body")
            assertEquals("the body is the fixture's, member for member", frame.getJSONObject("body").length(), body.length())
            assertEquals(frame.getJSONObject("body").getLong("secs"), body.getLong("secs"))
            assertEquals(frame.getJSONObject("body").getLong("rev"), body.getLong("rev"))
            assertEquals(frame.getString("name"), expected, ChatTimerCodec.ofFrame(sent.getJSONObject("body")))
            checked++
        }
        assertTrue("the fixture lists valid chat-timer frames", checked >= 4)
    }

    @Test
    fun `should write the timer of a message the way the receiver reads it`() {
        val cases = fixture.getJSONArray("message_timer")
        var checked = 0
        for (i in 0 until cases.length()) {
            val case = cases.getJSONObject(i)
            val expected = timerOf(case.optJSONObject("expect")) ?: continue

            val body = ReplyToCodec.bodyOf("hello", null, null, expected) as JSONObject

            assertEquals(case.getString("name"), expected, ChatTimerCodec.ofMessage(body.get(ChatTimerCodec.FIELD_TIMER)))
            assertEquals(expected, ReplyToCodec.splitBody(body.toString()).timer)
            checked++
        }
        assertTrue(checked > 5)
    }

    @Test
    fun `should offer only lifetimes a receiver adopts`() {
        for (secs in ChatTimerCodec.CHOICES) {
            assertEquals(ChatTimer(secs, 1), ChatTimerCodec.ofFrame(ChatTimerCodec.toJson(ChatTimer(secs, 1))))
        }
        assertEquals(0, ChatTimerCodec.CHOICES.first())
        assertEquals(ChatTimerCodec.CHOICES.sorted(), ChatTimerCodec.CHOICES)
    }

    @Test
    fun `should read shown as the fixture says`() {
        val cases = fixture.getJSONArray("shown")
        for (i in 0 until cases.length()) {
            val case = cases.getJSONObject(i)

            assertEquals(case.getString("name"), case.getBoolean("expect"), InviteVerificationCodec.parseShown(case.getJSONObject("body")))
        }
    }

    private fun timerOf(expect: JSONObject?): ChatTimer? = expect?.let { ChatTimer(it.getInt("secs"), it.getLong("rev")) }

    private fun strings(array: JSONArray): List<String> = (0 until array.length()).map { array.getString(it) }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    private fun b64(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    private companion object {
        const val RESOURCE = "control_frames_fixture.json"
        const val FIXTURE_SHA256 = "0705dcff7ddb48bddea69c0f7da0e3edbb6963f76e6903e0defe9e23c2a96d39"
    }
}
