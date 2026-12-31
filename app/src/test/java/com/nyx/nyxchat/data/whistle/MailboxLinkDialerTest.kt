package com.nyx.nyxchat.data.whistle

import com.nyx.nyxchat.data.local.database.entity.MailboxEntity
import com.nyx.nyxchat.data.wake.WakeSlot
import com.nyx.nyxchat.data.wake.WakeState
import com.nyx.nyxchat.data.wake.WakeTagStore
import com.nyx.nyxchat.domain.storage.StorageClock
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock

class MailboxLinkDialerTest {

    private fun key(seed: Int) = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { seed.toByte() })

    @Test
    fun `a mailbox with a hit still pending owes a dial, so the sweep tries it again`() = runTest {
        val registry: MailboxRegistry = mock {
            onBlocking { owing(any(), any()) } doReturn emptySet()
            onBlocking { all() } doReturn listOf("a" to key(1), "b" to key(2)).map { (name, key) -> MailboxEntity(did = "did:mb:$name", conversation = name, wakeKey = key, state = "ACTIVE") }
        }
        val store: WakeTagStore = mock { on { read() } doReturn WakeState(pending = setOf(WakeSlot.id(key(2)))) }

        val owing = MailboxLinkDialer(mock(), registry, StorageClock { 1L }, store, mock()).mailboxes().map { it.owes }

        assertEquals(listOf(false, true), owing)
    }
}
