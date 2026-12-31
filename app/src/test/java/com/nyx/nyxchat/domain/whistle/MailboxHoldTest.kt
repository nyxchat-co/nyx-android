package com.nyx.nyxchat.domain.whistle

import com.nyx.nyxchat.domain.devices.DeviceReceiveDids
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.kotlin.mock

/** Which DIDs no pass over several chats writes on. */
class MailboxHoldTest {

    private companion object {
        const val WHISTLE = "did:peer:2.whistle"
        const val MAILBOX = "did:peer:2.mailbox"
        const val MAIN = "did:peer:2.main"
    }

    private var maximum = false
    private val up = mutableSetOf<String>()

    private val mode = object : MaxAnonymityMode {
        override fun isOn() = maximum
        override val isLevelChosen = true
    }

    private val mailboxes: MailboxDids = object : MailboxDids by mock() {
        override suspend fun isMailboxOrUnknown(did: String) = did == MAILBOX
    }

    private val whistles = object : WhistleDids {
        override suspend fun isWhistleOrUnknown(did: String) = did == WHISTLE
        override fun isUp(did: String) = did == WHISTLE && did in up
    }

    private val hold = MailboxHold(
        mode = mode,
        mailboxes = { mailboxes },
        devices = { DeviceReceiveDids.None },
        links = { mock() },
        whistles = { whistles },
    )

    private suspend fun held() = listOf(WHISTLE, MAILBOX, MAIN).filter { hold.holds(it) }

    @Test
    fun `should hold a whistle account at every level, and a mailbox at Maximum`() = runTest {
        assertEquals(listOf(WHISTLE), held())
        assertEquals("no pass of the main connection takes its messages", false, hold.takes(WHISTLE, link = null))
        assertEquals("its own link does", true, hold.takes(WHISTLE, link = WHISTLE))

        maximum = true

        assertEquals(listOf(WHISTLE, MAILBOX), held())
    }

    @Test
    fun `should let a whistle account's own link write once it is up`() = runTest {
        assertEquals(false, hold.goesNow(WHISTLE))

        up += WHISTLE

        assertEquals(true, hold.goesNow(WHISTLE))
    }
}
