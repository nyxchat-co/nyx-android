package com.nyx.nyxchat.data.whistle

import androidx.room.Room
import com.nyx.nyxchat.data.attachments.transfer.DownloadConditions
import com.nyx.nyxchat.data.attachments.transfer.DownloadNetwork
import com.nyx.nyxchat.data.attachments.transfer.HeldDownloads
import com.nyx.nyxchat.data.attachments.transfer.TappedDownloads
import com.nyx.nyxchat.data.attachments.transfer.sealObject
import com.nyx.nyxchat.data.attachments.transfer.testAutoDownloadPolicy
import com.nyx.nyxchat.data.attachments.transfer.testReceivedItem
import com.nyx.nyxchat.data.devices.NewMailboxWait
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.GroupInviteEntity
import com.nyx.nyxchat.data.local.database.entity.GroupLeaveOutboxEntity
import com.nyx.nyxchat.data.local.database.entity.MailboxEntity
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.local.database.entity.SyncOutboxEntity
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Which mailboxes hold something the person did that no link of theirs has carried yet. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class MailboxOwingTest {

    private companion object {
        const val AUTH = 1_000L
        const val NOW = 9_000L
    }

    private lateinit var database: TestAppDatabase

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    private suspend fun mailbox(name: String) {
        database.conversationDao().insertConversation(ConversationEntity(id = name, displayName = null, participants = "[]", timestamp = 0, type = ConversationType.DIRECT.name, status = ConversationStatus.ACTIVE.name))
        database.mailboxDao().insert(MailboxEntity(did = "did:mb:$name", conversation = name, wakeKey = name, state = "ACTIVE", lastAuthAt = AUTH))
    }

    private fun sql(statement: String) = database.openHelper.writableDatabase.execSQL(statement)

    private suspend fun message(chat: String, status: MessageStatus, at: Long, ours: Boolean = true) = database.messageDao().insertNewMessage(
        MessageEntity(id = "$chat-m", wireId = if (ours) "$chat-m" else "w-$chat", conversationId = chat, senderId = "did:mb:$chat", content = "x", timestamp = at, status = status.name, type = MessageType.TEXT.name, wireSenderId = "did:mb:$chat"),
    )

    @Test
    fun `a queued report leaves a link pair's turn where it was`() = runTest {
        database.mailboxDao().insert(MailboxEntity(did = "did:mb:link", conversation = null, wakeKey = "link", state = "ACTIVE", lastAuthAt = AUTH))
        database.deviceDao().putOwnDevice(OwnDeviceEntity("d1", "Phone", "android", main = true, linkOurDid = "did:mb:link", linkPeerDid = "did:peer:theirs"))
        database.deviceDao().enqueueSync(SyncOutboxEntity(ownDeviceId = "d1", item = """{"t":"device-keys","root":"did:peer:r"}""", queuedAt = 2000L))

        assertEquals(emptyList<String>(), database.mailboxDao().owing(NOW))
    }

    @Test
    fun `a mailbox owes what the person did since its link last authenticated`() = runTest {
        database.deviceDao().putOwnDevice(OwnDeviceEntity("d1", "Laptop", "desktop", main = false, linkOurDid = "did:peer:ours", linkPeerDid = "did:peer:theirs"))
        for (name in listOf("deleted", "failed", "control", "gone", "older", "future", "received", "profile", "quiet", "told", "listed")) mailbox(name)

        sql("INSERT INTO chat_delete_outbox (our_did, peer_did, queued_at) VALUES ('did:mb:deleted', 'did:peer:p', 2000)")
        message("failed", MessageStatus.FAILED, 2000L)
        sql("INSERT INTO message_control_outbox (kind, conversation_id, target_sender_did, target_wire_id, recipient_did, queued_at) VALUES ('DELETE', 'control', 'a', 'b', 'c', 2000)")
        database.deviceDao().enqueueSync(SyncOutboxEntity(ownDeviceId = "d1", item = """{"t":"sent","conv":"x","via":["did:mb:gone","did:mb:theirs"]}""", queuedAt = 2000L))
        // Its link came up since, or the date is one a clock set back left behind, or it is nothing of the person's
        sql("INSERT INTO chat_delete_outbox (our_did, peer_did, queued_at) VALUES ('did:mb:older', 'did:peer:p', 500)")
        sql("INSERT INTO chat_delete_outbox (our_did, peer_did, queued_at) VALUES ('did:mb:future', 'did:peer:p', 90000)")
        message("received", MessageStatus.FAILED, 2000L, ours = false)
        sql("INSERT INTO message_control_outbox (kind, conversation_id, target_sender_did, target_wire_id, recipient_did, queued_at) VALUES ('PROFILE_NAME', 'profile', 'a', 'b', 'c', 2000)")

        // A list that tells of a removed device is the person's only when they said it goes at once
        sql("INSERT INTO message_control_outbox (kind, conversation_id, target_sender_did, target_wire_id, recipient_did, queued_at, removal) VALUES ('DEVICES', 'told', '', '', 'c', 2000, 2)")
        sql("INSERT INTO message_control_outbox (kind, conversation_id, target_sender_did, target_wire_id, recipient_did, queued_at, removal) VALUES ('DEVICES', 'listed', '', '', 'c', 2000, 1)")
        // Only a computer of the contact is still owed it: nothing is dialled for that
        mailbox("computer")
        sql("INSERT INTO devices (device_did, root_did, ik, this_device) VALUES ('their-computer', 'their-root', x'00', 0)")
        sql("INSERT INTO message_control_outbox (kind, conversation_id, target_sender_did, target_wire_id, recipient_did, queued_at, removal) VALUES ('DEVICES', 'computer', '', '', 'their-computer', 2000, 2)")

        assertEquals(setOf("did:mb:deleted", "did:mb:failed", "did:mb:control", "did:mb:gone", "did:mb:told"), database.mailboxDao().owing(NOW).toSet())
        assertEquals(true, database.mailboxDao().owesSync("did:mb:gone"))
        assertEquals(false, database.mailboxDao().owesSync("did:mb:quiet"))

        database.mailboxDao().markOwedTell("quiet")
        assertEquals(true, database.mailboxDao().owesTell("quiet"))
        database.mailboxDao().clearOwedTell("quiet")
        assertEquals(false, database.mailboxDao().owesTell("quiet"))
    }

    @Test
    fun `a row still queued after a few minutes owes a dial even when the link authenticated since`() = runTest {
        val now = 10_000_000L
        val authed = now - 1_000
        val minute = 60_000L
        for (name in listOf("old", "young", "delayed", "waiting")) {
            database.conversationDao().insertConversation(ConversationEntity(id = name, displayName = null, participants = "[]", timestamp = 0, type = ConversationType.DIRECT.name, status = ConversationStatus.ACTIVE.name))
            database.mailboxDao().insert(MailboxEntity(did = "did:mb:$name", conversation = name, wakeKey = name, state = "ACTIVE", lastAuthAt = authed))
        }
        sql("INSERT INTO chat_delete_outbox (our_did, peer_did, queued_at) VALUES ('did:mb:old', 'did:peer:p', ${now - 6 * minute})")
        sql("INSERT INTO chat_delete_outbox (our_did, peer_did, queued_at) VALUES ('did:mb:young', 'did:peer:p', ${now - 2 * minute})")
        // A leave that is put off counts from the time it is due
        database.groupLeaveOutboxDao().enqueue(listOf(GroupLeaveOutboxEntity(groupId = "g", recipientDid = "did:peer:p", ourGroupDid = "did:mb:delayed", queuedAt = now - 30 * minute, notBefore = now - 500)))
        database.groupLeaveOutboxDao().enqueue(listOf(GroupLeaveOutboxEntity(groupId = "h", recipientDid = "did:peer:p", ourGroupDid = "did:mb:waiting", queuedAt = now - 30 * minute, notBefore = now + minute)))

        assertEquals(setOf("did:mb:old", "did:mb:delayed"), database.mailboxDao().owing(now).toSet())
    }

    @Test
    fun `an invite waiting for its turn owes a dial of its contact's mailbox`() = runTest {
        for (name in listOf("invited", "other")) {
            database.conversationDao().insertConversation(
                ConversationEntity(id = name, displayName = null, participants = """[{"userId":"did:mb:$name"},{"userId":"did:peer:2.$name\u003d"}]""", timestamp = 0, type = ConversationType.DIRECT.name, status = ConversationStatus.ACTIVE.name),
            )
            database.mailboxDao().insert(MailboxEntity(did = "did:mb:$name", conversation = name, wakeKey = name, state = "ACTIVE", lastAuthAt = AUTH))
        }
        database.groupInviteDao().insertGroupInvite(GroupInviteEntity("i1", "g", "did:peer:2.invited=", "did:peer:2.group", "n1", "Bob", 2_000L, "QUEUED"))

        assertEquals(listOf("did:mb:invited"), database.mailboxDao().owing(NOW))
    }

    @Test
    fun `a download started and not finished owes a dial, once the link has not come up for a few minutes`() = runTest {
        val now = 10_000_000L
        downloadsAt(now, "stalled" to now - 6 * 60_000L, "fresh" to now - 60_000L, "done" to now - 6 * 60_000L)

        assertEquals(setOf("did:mb:stalled"), MailboxRegistry(mock(), dagger.Lazy { database.mailboxDao() }).owing(now))
    }

    @Test
    fun `a download held for an unmetered network owes no dial until one comes, unless the person tapped it`() = runTest {
        val now = 10_000_000L
        downloadsAt(now, "held" to now - 6 * 60_000L, "tapped" to now - 6 * 60_000L, type = ConversationType.GROUP, kind = "IMAGE")
        val network = MutableStateFlow(DownloadNetwork.METERED)
        val conditions = object : DownloadConditions {
            override val foreground = MutableStateFlow(true)
            override val network = network
        }
        val tapped = TappedDownloads().apply { add("tapped-item") }
        val held = HeldDownloads(testAutoDownloadPolicy { now }, conditions, tapped)
        val registry = MailboxRegistry(mock(), dagger.Lazy { database.mailboxDao() })

        assertEquals(setOf("did:mb:tapped"), registry.owing(now, held::held))

        network.value = DownloadNetwork.UNMETERED
        assertEquals(setOf("did:mb:held", "did:mb:tapped"), registry.owing(now, held::held))
    }

    @Test
    fun `a download that waits for a new mailbox to write owes no dial until the wait ends`() = runTest {
        val now = 10_000_000L
        downloadsAt(now, "waiting" to now - 6 * 60_000L)
        var waiting = true
        val waits: NewMailboxWait = mock { onBlocking { holdsSealing("did:mb:waiting") } doAnswer { waiting } }
        val held = HeldDownloads(testAutoDownloadPolicy { now }, MetNetwork, TappedDownloads(), dagger.Lazy { waits })
        val registry = MailboxRegistry(mock(), dagger.Lazy { database.mailboxDao() })

        assertEquals(emptySet<String>(), registry.owing(now, held::held))

        waiting = false
        assertEquals(setOf("did:mb:waiting"), registry.owing(now, held::held))
    }

    private object MetNetwork : DownloadConditions {
        override val foreground = MutableStateFlow(true)
        override val network = MutableStateFlow(DownloadNetwork.UNMETERED)
    }

    /** A chat on a mailbox for each name, its link last up at the time given, with one item started; done for "done". */
    private suspend fun downloadsAt(now: Long, vararg chats: Pair<String, Long>, type: ConversationType = ConversationType.DIRECT, kind: String = "FILE") {
        for ((name, authed) in chats) {
            database.conversationDao().insertConversation(ConversationEntity(id = name, displayName = null, participants = "[]", timestamp = 0, type = type.name, status = ConversationStatus.ACTIVE.name))
            database.mailboxDao().insert(MailboxEntity(did = "did:mb:$name", conversation = name, wakeKey = name, state = "ACTIVE", lastAuthAt = authed))
            message(name, MessageStatus.DELIVERED, minOf(2000L, now), ours = false)
            val state = if (name == "done") TransferState.AVAILABLE else TransferState.DOWNLOADING
            database.attachmentDao().insertAttachments(listOf(testReceivedItem("$name-item", "$name-m", state, sealObject(ByteArray(8)), kind = kind).copy(conversationId = name)))
        }
    }
}
