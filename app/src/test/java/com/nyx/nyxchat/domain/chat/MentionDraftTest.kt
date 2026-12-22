package com.nyx.nyxchat.domain.chat

import com.nyx.nyxchat.domain.model.Mention
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class MentionDraftTest {

    private val bob = MentionPick("did:key:zBob", "Bob")
    private val ana = MentionPick("did:key:zAna", "Ana Marić")

    @Test
    fun `an at sign opens a query at the cursor only at a word start`() {
        val cases = listOf(
            Triple("@", 1, MentionDraft.Query(0, "")),
            Triple("hi @Bo", 6, MentionDraft.Query(3, "Bo")),
            Triple("hi @Ana M", 9, MentionDraft.Query(3, "Ana M")),
            Triple("mail me@bob", 11, null),
            Triple("@ Bob", 5, null),
            Triple("@Bob\nhi", 7, null),
            Triple("hi @Bob", 3, null),
            Triple("", 0, null),
        )

        for ((text, cursor, expected) in cases) assertEquals("$text at $cursor", expected, MentionDraft.queryAt(text, cursor))
    }

    @Test
    fun `an at sign that starts a picked mention is a finished mention, not a query`() {
        assertEquals(null, MentionDraft.queryAt("@Bob ", 5, listOf("Bob")))
        assertEquals(MentionDraft.Query(0, "Bobb"), MentionDraft.queryAt("@Bobb", 5, listOf("Bob")))
    }

    @Test
    fun `a name matches by its start or the start of one of its words`() {
        assertTrue(MentionDraft.matches("Ana Marić", "ana"))
        assertTrue(MentionDraft.matches("Ana Marić", "mar"))
        assertTrue(MentionDraft.matches("Ana", ""))
        assertFalse(MentionDraft.matches("Ana Marić", "aric"))
    }

    @Test
    fun `a picked name is found where it stands in the text that is sent`() {
        val text = "hi @Bob and @Ana Marić!"

        val mentions = MentionDraft.resolve(text, listOf(ana, bob))

        assertEquals(listOf(Mention(3, 4, bob.did), Mention(12, 10, ana.did)), mentions)
    }

    @Test
    fun `a name that was edited, an address and a longer word are not mentions`() {
        assertEquals(emptyList<Mention>(), MentionDraft.resolve("hi @Bo", listOf(bob)))
        assertEquals(emptyList<Mention>(), MentionDraft.resolve("me@Bob x", listOf(bob)))
        assertEquals(emptyList<Mention>(), MentionDraft.resolve("hi @Bobby", listOf(bob)))
        assertEquals(emptyList<Mention>(), MentionDraft.resolve("hi @Bob", emptyList()))
    }

    @Test
    fun `two members with one name are given out in pick order, and the longer name wins`() {
        val other = MentionPick("did:key:zBob2", "Bob")
        val longer = MentionPick("did:key:zBobby", "Bob Dylan")

        val twice = MentionDraft.resolve("@Bob @Bob", listOf(bob, other))
        val both = MentionDraft.resolve("@Bob Dylan", listOf(bob, longer))

        assertEquals(listOf(bob.did, other.did), twice.map { it.did })
        assertEquals(listOf(longer.did), both.map { it.did })
    }

    @Test
    fun `only the first twenty mentions of a text count`() {
        val text = "@Bob ".repeat(21).trim()

        assertEquals(20, MentionDraft.resolve(text, listOf(bob)).size)
    }
}
