package com.nyx.nyxchat.domain.control

import com.nyx.nyxchat.utils.Base64Url
import org.json.JSONObject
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
 * The edges of the control-frame codecs the shared fixture does not reach: the clamping of a
 * message's timer, the tie order, the revision jump bound, the emoji limits, the stored form of a
 * system line, the bounds of an edit, and the redaction of every value that holds a DID or a tag.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class ControlCodecsTest {

    private fun timer(secs: Any?, rev: Any?) = JSONObject().put("secs", secs).put("rev", rev)

    // the timer of a message

    @Test
    fun `should clamp the timer a message carries and never refuse the message over it`() {
        assertEquals(ChatTimer(0, 1), ChatTimerCodec.ofMessage(timer(0, 1)))
        assertEquals(ChatTimer(0, 1), ChatTimerCodec.ofMessage(timer(-5, 1)))
        assertEquals(ChatTimer(30, 1), ChatTimerCodec.ofMessage(timer(1, 1)))
        assertEquals(ChatTimer(30, 1), ChatTimerCodec.ofMessage(timer(29, 1)))
        assertEquals(ChatTimer(60, 1), ChatTimerCodec.ofMessage(timer(60, 1)))
        assertEquals(ChatTimer(2_419_200, 1), ChatTimerCodec.ofMessage(timer(2_419_201, 1)))
        assertEquals(ChatTimer(2_419_200, 1), ChatTimerCodec.ofMessage(timer(Long.MAX_VALUE, 1)))
    }

    @Test
    fun `should read no timer from a member that is not a timer`() {
        assertNull(ChatTimerCodec.ofMessage(null))
        assertNull(ChatTimerCodec.ofMessage("60"))
        assertNull(ChatTimerCodec.ofMessage(timer(60, 0)))
        assertNull(ChatTimerCodec.ofMessage(timer(60, -1)))
        assertNull(ChatTimerCodec.ofMessage(timer(60, Long.MAX_VALUE)))
        assertNull(ChatTimerCodec.ofMessage(timer(60.5, 1)))
        assertNull(ChatTimerCodec.ofMessage(timer("60", 1)))
        assertNull(ChatTimerCodec.ofMessage(timer(true, 1)))
        assertNull(ChatTimerCodec.ofMessage(JSONObject().put("secs", 60)))
    }

    @Test
    fun `should hold a revision to 1 through 2^53 - 1, so stepping a chat to the top is out of reach`() {
        assertEquals(ChatTimer(60, 2_147_483_648L), ChatTimerCodec.ofMessage(timer(60, 2_147_483_648L)))
        assertEquals(ChatTimer(60, ChatTimerCodec.MAX_REV), ChatTimerCodec.ofMessage(timer(60, ChatTimerCodec.MAX_REV)))
        assertNull(ChatTimerCodec.ofMessage(timer(60, ChatTimerCodec.MAX_REV + 1)))
        assertNull(ChatTimerCodec.ofFrame(timer(60, ChatTimerCodec.MAX_REV + 1)))
        assertEquals(ChatTimer(60, ChatTimerCodec.MAX_REV), ChatTimerCodec.ofFrame(timer(60, ChatTimerCodec.MAX_REV)))
        // Steps of 1 024 from the bottom: 2^43 of them, where Int.MAX_VALUE was 2.1 million
        assertTrue(ChatTimerCodec.MAX_REV / ChatTimerCodec.MAX_REV_JUMP > 1L shl 40)
    }

    @Test
    fun `should refuse to seed a group past 2^31 from an invite`() {
        assertEquals(ChatTimer(3_600, ChatTimerCodec.MAX_INVITE_REV), ChatTimerCodec.ofInvite(timer(3_600, ChatTimerCodec.MAX_INVITE_REV)))
        assertNull(ChatTimerCodec.ofInvite(timer(3_600, ChatTimerCodec.MAX_INVITE_REV + 1)))
        assertNull(ChatTimerCodec.ofInvite(timer(3_600, ChatTimerCodec.MAX_REV)))
        assertEquals(ChatTimer(30, 1), ChatTimerCodec.ofInvite(timer(1, 1)))
        assertNull(ChatTimerCodec.ofInvite("60"))
    }

    @Test
    fun `should order timers by revision, then the shorter non-zero value, and off last`() {
        assertTrue(ChatTimerCodec.supersedes(ChatTimer(60, 2), ChatTimer(3_600, 1)))
        assertFalse(ChatTimerCodec.supersedes(ChatTimer(60, 1), ChatTimer(3_600, 2)))
        assertTrue("a tie goes to the shorter", ChatTimerCodec.supersedes(ChatTimer(60, 2), ChatTimer(3_600, 2)))
        assertFalse(ChatTimerCodec.supersedes(ChatTimer(3_600, 2), ChatTimer(60, 2)))
        assertTrue("a tie against off goes to a timer", ChatTimerCodec.supersedes(ChatTimer(3_600, 2), ChatTimer(0, 2)))
        assertFalse("off never wins a tie", ChatTimerCodec.supersedes(ChatTimer(0, 2), ChatTimer(3_600, 2)))
        assertFalse("equal replaces nothing", ChatTimerCodec.supersedes(ChatTimer(60, 2), ChatTimer(60, 2)))
    }

    @Test
    fun `should bound how far ahead a revision may jump`() {
        assertTrue(ChatTimerCodec.isWithinJump(ChatTimer(60, 1_025), ChatTimer(60, 1)))
        assertFalse(ChatTimerCodec.isWithinJump(ChatTimer(60, 1_026), ChatTimer(60, 1)))
        assertTrue(ChatTimerCodec.isWithinJump(ChatTimer(60, 1), ChatTimer(60, Int.MAX_VALUE.toLong())))
        assertFalse("no overflow past Int.MAX_VALUE", ChatTimerCodec.isWithinJump(ChatTimer(60, Int.MAX_VALUE.toLong()), ChatTimer(60, Int.MAX_VALUE - 2_000L)))
        assertFalse("no overflow at the ceiling", ChatTimerCodec.isWithinJump(ChatTimer(60, Long.MAX_VALUE), ChatTimer(60, ChatTimerCodec.MAX_REV)))
        assertTrue(ChatTimerCodec.isWithinJump(ChatTimer(60, ChatTimerCodec.MAX_REV), ChatTimer(60, ChatTimerCodec.MAX_REV - 1_024)))
    }

    // emoji

    @Test
    fun `should hold an emoji to 12 code points and 48 bytes`() {
        val twelve = "😀".repeat(12)
        val thirteen = "😀".repeat(13)

        assertTrue(EmojiRules.isValid(twelve))
        assertFalse(EmojiRules.isValid(thirteen))
        // 12 code points of 4 bytes is 48 bytes: at the limit
        assertEquals(48, twelve.toByteArray(Charsets.UTF_8).size)
        // 12 code points of 3 bytes fit in 36, so the byte cap is the second line of defence only
        assertTrue(EmojiRules.isValid("❤".repeat(12)))
    }

    @Test
    fun `should take a digit, a hash or a star only as the base of a keycap`() {
        assertTrue(EmojiRules.isValid("1⃣"))
        assertTrue(EmojiRules.isValid("#️⃣"))
        assertTrue(EmojiRules.isValid("*️⃣"))
        assertFalse(EmojiRules.isValid("1"))
        assertFalse(EmojiRules.isValid("1️"))
        assertFalse(EmojiRules.isValid("a⃣"))
        assertFalse(EmojiRules.isValid("😀1"))
    }

    @Test
    fun `should refuse text, a link and a lone surrogate as an emoji`() {
        assertFalse(EmojiRules.isValid("https://example.org"))
        assertFalse(EmojiRules.isValid("\uD83D"))
        assertFalse(EmojiRules.isValid("😀 text"))
        assertFalse(EmojiRules.isValid("\u0000"))
    }

    // system line

    @Test
    fun `should write and read the code of a timer line`() {
        val content = SystemLineCodec.timerContent(3_600, "did:key:zWho")

        assertEquals(SystemLine.TimerChanged(3_600, "did:key:zWho"), SystemLineCodec.decode(content))
        assertEquals(SystemLine.TimerChanged(0, null), SystemLineCodec.decode(SystemLineCodec.timerContent(0, null)))
    }

    @Test
    fun `should write and read the code of a member line`() {
        listOf(
            Triple(SystemLine.MemberEvent.JOINED, null, null),
            Triple(SystemLine.MemberEvent.LEFT, null, null),
            Triple(SystemLine.MemberEvent.REMOVED, "did:key:zRemover", "did:key:zRemover"),
        ).forEach { (event, writtenBy, readBy) ->
            val content = SystemLineCodec.memberContent(event, "did:key:zMember", writtenBy)

            assertEquals(event.name, SystemLine.MemberChanged(event, "did:key:zMember", readBy), SystemLineCodec.decode(content))
        }
    }

    @Test
    fun `should write and read the code of a name line and of a group rename line`() {
        assertEquals(SystemLine.NameChanged("did:key:zPeer", "Ana", "Anna"), SystemLineCodec.decode(SystemLineCodec.nameContent("did:key:zPeer", "Ana", "Anna")))
        assertEquals(SystemLine.GroupRenamed("did:key:zCreator", "Home"), SystemLineCodec.decode(SystemLineCodec.groupNameContent("did:key:zCreator", "Home")))
        listOf(
            """{"k":"name","did":"did:key:zPeer","was":"Ana"}""",
            """{"k":"name","did":"did:key:zPeer","was":"Ana","now":""}""",
            """{"k":"name","did":"","was":"Ana","now":"Anna"}""",
            """{"k":"name","did":"did:key:zPeer","was":5,"now":"Anna"}""",
            """{"k":"gname","by":"did:key:zCreator"}""",
            """{"k":"gname","by":" ","now":"Home"}""",
        ).forEach { assertNull(it, SystemLineCodec.decode(it)) }
    }

    @Test
    fun `should read no member line from content with a missing or unknown part`() {
        listOf(
            """{"k":"member","ev":"joined"}""",
            """{"k":"member","ev":"joined","did":""}""",
            """{"k":"member","ev":"joined","did":"  "}""",
            """{"k":"member","ev":"joined","did":5}""",
            """{"k":"member","ev":"promoted","did":"did:key:zMember"}""",
            """{"k":"member","did":"did:key:zMember"}""",
            """{"k":"member","ev":"removed","did":"did:key:zMember"}""",
            """{"k":"member","ev":"removed","did":"did:key:zMember","by":""}""",
        ).forEach { assertNull(it, SystemLineCodec.decode(it)) }
    }

    @Test
    fun `should read no line from content that is not a code this build knows`() {
        assertNull(SystemLineCodec.decode("plain text"))
        assertNull(SystemLineCodec.decode("{not json"))
        assertNull(SystemLineCodec.decode("""{"k":"other","secs":1}"""))
        assertNull(SystemLineCodec.decode("""{"k":"timer","secs":-1}"""))
        assertNull(SystemLineCodec.decode("""{"k":"timer","secs":"60"}"""))
        assertNull(SystemLineCodec.decode("""{"k":"timer"}"""))
    }

    // edits

    @Test
    fun `should bound an edit by the chat budget and refuse a NUL`() {
        fun edit(text: String) = MessageEditCodec.parse(JSONObject().put("id", "m1").put("at", 1).put("text", text))

        assertNotNull(edit("fine"))
        assertNull(edit("a\u0000b"))
        assertNull(edit("   "))
        assertNull(edit("x".repeat(200_000)))
    }

    @Test
    fun `should drop a link preview of an edit that breaks the preview rules and keep the edit`() {
        val frame = MessageEditCodec.parse(
            JSONObject().put("id", "m1").put("at", 1).put("text", "see https://example.org").put("link_preview", JSONObject().put("url", "not a url")),
        )

        assertNotNull(frame)
        assertNull(frame?.linkPreview)
    }

    // canonical base64

    @Test
    fun `should read only canonical unpadded base64url`() {
        val bytes = ByteArray(8) { it.toByte() }
        val text = Base64Url.encode(bytes)

        assertEquals(bytes.toList(), Base64Url.decode(text, 8)?.toList())
        assertNull("padded", Base64Url.decode("$text=", 8))
        assertNull("standard alphabet", Base64Url.decode(text.replace('-', '+').replace('_', '/') + "+", 8))
        assertNull("wrong length", Base64Url.decode(text, 9))
        assertNull("trailing bits set", Base64Url.decode("AAAAAAAAAAB", 8))
        assertNull("whitespace", Base64Url.decode(" $text", 8))
    }

    // known tags

    @Test
    fun `should refuse a known set of the wrong shape`() {
        fun body(value: Any) = JSONObject().put("known", value)
        assertNull(InviteVerificationCodec.parseKnown(null))
        assertNull(InviteVerificationCodec.parseKnown(body(7)))
        assertNull(InviteVerificationCodec.parseKnown(body(Base64Url.encode(ByteArray(KnownTags.BYTE_COUNT - 6)))))
        assertNull(InviteVerificationCodec.parseKnown(body(Base64Url.encode(ByteArray(KnownTags.BYTE_COUNT)) + "=")))
        assertNotNull(InviteVerificationCodec.parseKnown(body(Base64Url.encode(ByteArray(KnownTags.BYTE_COUNT)))))
    }

    @Test
    fun `should say true for shown only when it is the boolean true`() {
        assertTrue(InviteVerificationCodec.parseShown(JSONObject().put("shown", true)))
        assertFalse(InviteVerificationCodec.parseShown(JSONObject().put("shown", false)))
        assertFalse(InviteVerificationCodec.parseShown(JSONObject().put("shown", "true")))
        assertFalse(InviteVerificationCodec.parseShown(JSONObject().put("shown", 1)))
        assertFalse(InviteVerificationCodec.parseShown(JSONObject()))
        assertFalse(InviteVerificationCodec.parseShown(null))
    }

    // redaction

    @Test
    fun `should keep every DID, tag and text out of a value's string form`() {
        val did = "did:key:zSecretDid"
        val tags = KnownTags.of(KnownTags.build(listOf(ByteArray(6))))!!
        val reaction = ReactionFrame("m1", did, "👍", 5)
        val edit = MessageEditFrame("m1", 5, "secret text", null)
        val line = SystemLine.TimerChanged(60, did)
        val member = SystemLine.MemberChanged(SystemLine.MemberEvent.REMOVED, did, did)

        val rendered = listOf(tags.toString(), reaction.toString(), edit.toString(), line.toString(), member.toString())

        rendered.forEach { text ->
            assertFalse(text, text.contains(did))
            assertFalse(text, text.contains("secret text"))
            assertFalse(text, text.contains("👍"))
        }
    }
}
