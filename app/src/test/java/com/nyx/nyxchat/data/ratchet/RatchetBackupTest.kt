package com.nyx.nyxchat.data.ratchet

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The backup cases of the pairwise ratchet: the archive carries no ratchet state, and
 * a pickle that did reach a device with another `pickle_key` does not open.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class RatchetBackupTest {

    private val networks = RatchetNetworks()

    @After
    fun tearDown() = networks.close()

    private fun TestScope.network() = networks.open(this)

    @Test
    fun `the archive of a device with live sessions holds no ratchet or journal row, and the restored device starts with none`() = runTest {
        val net = network()
        val chat = net.chatting()
        chat.bob.send(chat.chatB, BOB, "secret reply")
        net.settle()
        // The device does hold what must stay out
        assertTrue(chat.alice.rowCount("ratchet_accounts") > 0)
        assertTrue(chat.alice.rowCount("ratchet_sessions") > 0)
        assertTrue(chat.alice.rowCount("ratchet_peers") > 0)
        assertTrue(chat.alice.rowCount("inbox_journal") > 0)

        val text = net.archiveTextOf(chat.alice)

        for (table in listOf("ratchet_accounts", "ratchet_sessions", "ratchet_peers", "inbox_journal")) {
            assertFalse("$table is in the archive", text.contains("\"t\":\"$table\""))
        }
        // The same archive does carry the conversation, so the search above looks at the right thing
        assertTrue(text.contains("\"t\":\"messages\""))
        assertTrue(text.contains("secret reply"))

        val restored = net.restoredFrom(net.backupOf(chat.alice), "alice2", ALICE)
        assertEquals(0, restored.rowCount("ratchet_accounts"))
        assertEquals(0, restored.rowCount("ratchet_sessions"))
        assertEquals(0, restored.rowCount("ratchet_peers"))
        assertEquals(0, restored.rowCount("inbox_journal"))
        assertEquals(listOf("secret reply"), restored.textsFrom(chat.chatA, BOB))
    }

    @Test
    fun `a pickle carried to a device with another pickle key does not open, and a frame for it is dropped without a message`() = runTest {
        val net = network()
        val chat = net.chatting(alicePickleKey = "key-one")

        // The device's ratchet tables copied onto one whose engine seals under another key
        val moved = net.peer("alice-moved", ALICE, pickleKey = "key-two")
        val movedChat = moved.seedDirect(ALICE, BOB)
        val source = chat.alice.database.ratchetDao()
        val target = moved.database.ratchetDao()
        target.putAccount(checkNotNull(source.getAccount(ALICE)))
        source.sessionsOf(ALICE, BOB).forEach { target.putSession(it) }
        target.putPeer(checkNotNull(source.getPeer(ALICE, BOB)))
        chat.alice.online = false
        chat.alice.disconnect()

        // Sending finds the session and cannot use it
        val refused = runCatching { moved.service.encrypt(ALICE, BOB, "x".toByteArray()) }.exceptionOrNull()
        assertTrue(refused is RatchetCryptoException)
        assertEquals(RatchetFailure.BAD_PICKLE, (refused as RatchetCryptoException).failure)
        assertNotNull(source.getAccount(ALICE))

        // Receiving: Bob writes on the session he has, and nothing of it is shown
        val inits = net.mediator.posted.count { it.type == RatchetWire.TYPE_INIT }
        moved.connect()
        chat.bob.send(chat.chatB, BOB, "can you read this")
        net.settle()
        assertEquals(emptyList<String>(), moved.textsFrom(movedChat, BOB))
        assertEquals(0, moved.journalRows("PENDING"))
        // The design is silent on what follows. The code asks for a reset, but the account that would mint the
        // bundle is the pickle that does not open, so no init leaves and the pair stays silent: this pins that
        assertEquals(inits, net.mediator.posted.count { it.type == RatchetWire.TYPE_INIT })
    }
}
