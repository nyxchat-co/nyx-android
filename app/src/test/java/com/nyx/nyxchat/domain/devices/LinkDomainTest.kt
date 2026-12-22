package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.domain.model.InviteKeys
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class LinkDomainTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun code(did: String = "did:peer:link-new", level: PrivacyLevel = PrivacyLevel.STANDARD) = LinkCode(did, "ab".repeat(16), level, "android", InviteKeys(ByteArray(32) { 1 }, ByteArray(32) { 2 }, 3, ByteArray(32) { 4 }))

    private fun rule(
        code: LinkCode = code(),
        account: PrivacyLevel = PrivacyLevel.STANDARD,
        main: Boolean = true,
        subscribed: Boolean = true,
        linked: List<String> = emptyList(),
    ) = LinkRules.check(code, account, main, subscribed, linked)

    @Test
    fun `the rules name the first thing that refuses a device`() {
        assertNull(rule())
        assertEquals(LinkRefusal.NOT_MAIN, rule(main = false))
        assertEquals(LinkRefusal.NO_SUBSCRIPTION, rule(subscribed = false))
        assertEquals(LinkRefusal.LEVEL_BELOW, rule(account = PrivacyLevel.TOR, code = code(level = PrivacyLevel.STANDARD)))
        assertEquals(LinkRefusal.ALREADY_LINKED, rule(linked = listOf("did:peer:link-new")))
        assertEquals(LinkRefusal.LIMIT, rule(linked = List(4) { "did:peer:other$it" }))
        assertNull(rule(linked = List(3) { "did:peer:other$it" }))
    }

    @Test
    fun `an account at Maximum links a device at Maximum and refuses one below`() {
        assertNull(rule(account = PrivacyLevel.MAXIMUM, code = code(level = PrivacyLevel.MAXIMUM)))
        assertEquals(LinkRefusal.LEVEL_BELOW, rule(account = PrivacyLevel.MAXIMUM, code = code(level = PrivacyLevel.TOR)))
    }

    @Test
    fun `a link code round trips and is told apart from other codes`() {
        val text = LinkCodec.encode(code())
        assertTrue(LinkCodec.isLink(text))
        val parsed = LinkCodec.parse(text)!!
        assertEquals("did:peer:link-new", parsed.did)
        assertEquals(PrivacyLevel.STANDARD, parsed.level)
        assertFalse(LinkCodec.isLink("""{"did":"did:peer:x","nonce":"n","name":"a"}"""))
        assertNull(LinkCodec.parse("""{"v":1,"kind":"link","did":"did:peer:x"}"""))
        assertNull(LinkCodec.parse("not json"))
    }

    @Test
    fun `a snapshot is cut in chunks and put back in order`() {
        val archive = Random(1).nextBytes(100_000)
        val chunks = SnapshotChunker.split("s1", archive, chunkBytes = 32 * 1024)
        assertEquals(4, chunks.size)
        val target = tmp.newFile()
        val assembler = SnapshotAssembler({ target })
        val steps = chunks.map(assembler::take)
        assertTrue(steps.dropLast(1).all { it == SnapshotStep.Progress })
        assertArrayEquals(archive, target.readBytes())
        assertTrue(steps.last() is SnapshotStep.Complete)
    }

    @Test
    fun `a chunk out of order, from another snapshot or past the bound is dropped`() {
        val chunks = SnapshotChunker.split("s1", ByteArray(100), chunkBytes = 40)
        val assembler = SnapshotAssembler({ tmp.newFile() }, maxBytes = 90)
        assertEquals(SnapshotStep.Progress, assembler.take(chunks[0]))
        assertEquals(SnapshotStep.Ignored, assembler.take(chunks[2]))
        assertEquals(SnapshotStep.Ignored, assembler.take(SnapshotChunk("other", 1, false, ByteArray(1))))
        assertEquals(SnapshotStep.Progress, assembler.take(chunks[1]))
        assertEquals(SnapshotStep.Ignored, assembler.take(chunks[2]))
    }

    @Test
    fun `list versions start in a small range and step forward`() {
        val first = ListVersions.next(null)!!
        assertTrue(first in 1..(1L shl 24))
        val second = ListVersions.next(first)!!
        assertTrue(second - first in 1..(1L shl 16))
        assertNull(ListVersions.next(0xFFFF_FFFFL))
    }

    @Test
    fun `an own list item round trips through its sync form`() {
        val item = LinkItems.ask(Ask("id1", LinkItems.OP_SHOW_CODE, org.json.JSONObject()))
        assertEquals("id1", LinkItems.parseAsk(item)?.id)
        assertNull(LinkItems.parseAnswer(item))
    }

    @Test
    fun `a contact item keeps its rows through the wire, and an item of another shape is dropped`() {
        val row = ContactRow("did:peer:a", LinkItems.KIND_DIRECT, "Ana", listOf("""{"t":"contacts","rows":[{"did":"did:peer:a"}]}"""))

        val back = LinkItems.parseContact(LinkItems.contact(listOf(row)))!!.single()

        assertEquals("did:peer:a", back.conv)
        assertEquals(LinkItems.KIND_DIRECT, back.kind)
        assertEquals("Ana", back.name)
        assertEquals(1, back.data.size)
        assertNull(LinkItems.parseContact(com.nyx.nyxchat.domain.sync.SyncItem.Other("contact", """{"t":"contact","rows":[{"conv":"x","kind":"whistle"}]}""")))
        assertNull(LinkItems.parseContact(com.nyx.nyxchat.domain.sync.SyncItem.Other("contact", """{"t":"contact","rows":[]}""")))
    }
}
