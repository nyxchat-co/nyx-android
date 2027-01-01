package com.nyx.nyxchat.data.whistle

import com.nyx.nyxchat.data.local.database.dao.MailboxDao
import com.nyx.nyxchat.data.local.database.entity.MailboxEntity
import com.nyx.nyxchat.data.navia.NaviaManager
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.util.Random

class MailboxRegistryGenTest {

    private val navia: NaviaManager = mock()
    private val dao: MailboxDao = mock()

    /** Answers the numbers it is given, in order, and fails on one outside the bound it is asked. */
    private class ScriptedRandom(private val draws: ArrayDeque<Int>) : Random() {
        override fun nextInt(bound: Int): Int = draws.removeFirst().also { assertTrue(it in 0 until bound) }
    }

    @Test
    fun `each new mailbox row starts its gen at its own number below 32768`() = runTest {
        var minted = 0
        whenever(navia.generateMailboxDid(any(), any())).thenAnswer { "did:peer:2.box${minted++}" }
        val registry = MailboxRegistry(navia, dagger.Lazy { dao }, ScriptedRandom(ArrayDeque(listOf(5, 32_767))))

        registry.mint("https://m.example", emptyList(), conversation = null)
        registry.mint("https://m.example", emptyList(), conversation = null)

        val rows = argumentCaptor<MailboxEntity>()
        verify(dao, times(2)).insert(rows.capture())
        assertEquals(listOf(5, 32_767), rows.allValues.map { it.gen })
        assertNotEquals(rows.firstValue.gen, rows.secondValue.gen)
    }

    @Test
    fun `a gen of 0 is still sent, because the server compares it with the stored one`() = runTest {
        whenever(dao.get("did:peer:2.box")).thenReturn(MailboxEntity(did = "did:peer:2.box", wakeKey = "k", state = "ACTIVE", gen = 0))
        val registry = MailboxRegistry(navia, dagger.Lazy { dao }, Random(1))

        assertEquals(0, registry.gen("did:peer:2.box"))
    }

    @Test
    fun `a mailbox is closed once Navia still knows it and its row is gone`() = runTest {
        whenever(navia.isMailboxDidIfOpen("did:peer:2.gone")).thenReturn(true)
        whenever(navia.isMailboxDidIfOpen("did:peer:2.open")).thenReturn(true)
        whenever(navia.isMailboxDidIfOpen("did:peer:2.other")).thenReturn(false)
        whenever(dao.get("did:peer:2.open")).thenReturn(MailboxEntity(did = "did:peer:2.open", wakeKey = "k", state = "CLOSING"))
        val registry = MailboxRegistry(navia, dagger.Lazy { dao }, Random(1))

        assertEquals(listOf(true, false, false), listOf("did:peer:2.gone", "did:peer:2.open", "did:peer:2.other").map { registry.isClosed(it) })
    }
}
