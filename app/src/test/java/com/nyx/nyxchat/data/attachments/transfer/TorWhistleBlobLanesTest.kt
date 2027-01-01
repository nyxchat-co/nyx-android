package com.nyx.nyxchat.data.attachments.transfer

import androidx.room.Room
import com.nyx.nyxchat.data.attachments.control.BlobControlFailure
import com.nyx.nyxchat.data.attachments.control.BlobControlResult
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.tor.OnionFixtures
import com.nyx.nyxchat.data.whistle.ControlReply
import com.nyx.nyxchat.data.whistle.WhistleControl
import com.nyx.nyxchat.domain.devices.DeviceReceiveDids
import com.nyx.nyxchat.domain.devices.PeerDevices
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.websocket.model.MediatorFeature
import com.nyx.nyxchat.domain.whistle.MailboxDids
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * [TorWhistleBlobLanes] (`docs/protocols/attachments.md`): the lane of a whistle thread is built
 * from its own participants, the account being the whistle DID and the `target` the organisation's
 * DID read at each request, and its bytes go on a client made for the account's isolation key.
 * No other conversation has a lane.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class TorWhistleBlobLanesTest {

    private companion object {
        const val WHISTLE_ID = "whistle-1"
        const val OTHER_WHISTLE_ID = "whistle-2"
        const val DIRECT_ID = "direct-1"
        const val LINKED_ID = "linked-chat"
        const val ROOT_DID = "did:peer:2.EzRoot"
        const val MAILBOX_ID = "mailbox-1"
        const val MAILBOX_DID = "did:peer:2.EzMailboxOwn"
        const val MAILBOX_PEER_DID = "did:peer:2.EzMailboxPeer"
        const val WHISTLE_DID = "did:peer:2.EzWhistleOwnAccount"
        const val OTHER_WHISTLE_DID = "did:peer:2.EzWhistleOther"
        const val OPENER_DID = "did:peer:2.EzOpener"
        const val THREAD_DID = "did:peer:2.EzThread"
        const val BLOB = "0m2JeFP9JgrI1NtrYYWwSg"
        const val CT_SIZE = 483_528L
    }

    private class RecordingControl : WhistleControl {
        val asked = mutableListOf<Pair<String, JSONObject>>()
        override val authentications: SharedFlow<String> = MutableSharedFlow()

        /** The answers to the next requests, in order; a request after them times out on connection 1. */
        val answers = ArrayDeque<ControlReply>()

        override suspend fun request(whistleDid: String, type: String, requires: Set<MediatorFeature>, members: JSONObject, timeoutMs: Long): ControlReply {
            asked += whistleDid to JSONObject(members.toString())
            return answers.removeFirstOrNull() ?: ControlReply(ControlResult.TimedOut, 1)
        }
    }

    private lateinit var database: TestAppDatabase
    private val control = RecordingControl()
    private val mailboxControl = RecordingControl()
    private val held = mutableListOf<String>()
    private val keys = mutableListOf<String>()

    @Before
    fun setUp() = runTest {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        database.conversationDao().insertConversation(conversation(WHISTLE_ID, ConversationType.WHISTLE, WHISTLE_DID, OPENER_DID))
        database.conversationDao().insertConversation(conversation(OTHER_WHISTLE_ID, ConversationType.WHISTLE, OTHER_WHISTLE_DID, THREAD_DID))
        database.conversationDao().insertConversation(conversation(MAILBOX_ID, ConversationType.DIRECT, MAILBOX_DID, MAILBOX_PEER_DID))
        database.conversationDao().insertConversation(conversation(DIRECT_ID, ConversationType.DIRECT, "did:peer:2.EzMine", "did:peer:2.EzTheirs"))
    }

    @After
    fun tearDown() {
        database.close()
    }

    /** This device as a linked one: it speaks as [MAILBOX_DID] under [ROOT_DID], and as itself under anything else. */
    private val linkedDids = object : DeviceReceiveDids {
        override suspend fun linkDids() = emptyList<String>()

        override suspend fun speakingAs(dids: List<String>) = dids.map { if (it == ROOT_DID) MAILBOX_DID else it }
    }

    private val mailboxDids = object : MailboxDids {
        override suspend fun isMailbox(did: String) = did == MAILBOX_DID

        override suspend fun withoutMailboxes(dids: List<String>) = dids.filter { it != MAILBOX_DID }

        override suspend fun hasAny() = true
    }

    private fun lanes(ownDids: DeviceReceiveDids = DeviceReceiveDids.None, writesNothingYet: Boolean = false, linked: Boolean = false, awaiting: String? = null) = TorWhistleBlobLanes(
        conversations = database.conversationDao(),
        control = control,
        mailboxControl = mailboxControl,
        mailboxDids = mailboxDids,
        onionHosts = OnionFixtures.hosts,
        foreground = { true },
        newClient = { key ->
            keys += key
            OkHttpClient()
        },
        holdMailbox = { did, _ -> held += did },
        ownDids = ownDids,
        writesNothingYet = { writesNothingYet && it == MAILBOX_DID },
        linkedDevice = { linked },
        awaitsMailbox = { it == awaiting },
    )

    @Test
    fun `should ask a linked device's chat blobs from the mailbox it speaks as under the DID the chat names`() = runTest {
        // Given - the chat keeps the main device's DID, which is no mailbox here
        database.conversationDao().insertConversation(conversation(LINKED_ID, ConversationType.DIRECT, ROOT_DID, MAILBOX_PEER_DID))
        val lanes = lanes(ownDids = linkedDids, linked = true)

        // When
        val lane = lanes.laneOf(LINKED_ID)!!
        lane.grants.requestUpload(CT_SIZE, listOf(BlobTransport.RELAY))
        lane.grants.requestDownload(BLOB, CT_SIZE, listOf(BlobTransport.RELAY))

        // Then - the lane, the account and the chat's place among the mailbox chats are all the device's own mailbox's
        assertTrue(lane.mailbox)
        assertEquals(MAILBOX_DID, lanes.accountOf(LINKED_ID)?.did)
        assertEquals(listOf(MAILBOX_DID, MAILBOX_DID), mailboxControl.asked.map { it.first })
        assertTrue(control.asked.isEmpty())
        assertEquals(MAILBOX_DID, RoomMailboxChats(database.conversationDao(), mailboxDids, linkedDids, maximum(true), PeerDevices.None).mailboxDidOf(LINKED_ID))
    }

    @Test
    fun `should ask nothing of a mailbox that writes nothing yet, as of a link that is down`() = runTest {
        // Given
        val lanes = lanes(writesNothingYet = true)

        // When
        val grants = lanes.laneOf(MAILBOX_ID)!!.grants
        val answers = listOf(
            grants.requestUpload(CT_SIZE, listOf(BlobTransport.RELAY)),
            grants.requestDownload(BLOB, CT_SIZE, listOf(BlobTransport.RELAY)),
            grants.delete(BLOB),
            lanes.laneOfMailbox(MAILBOX_DID).grants.delete(BLOB),
        )

        // Then - each waits for a link, and no frame was written
        answers.forEach { assertEquals(BlobControlFailure.NotSent(ControlResult.NotSent.Reason.NOT_CONNECTED), (it as BlobControlResult.Failed).failure) }
        assertTrue(mailboxControl.asked.isEmpty())
    }

    @Test
    fun `should count a delete at a linked device's mailbox as done and ask nothing, the blob maybe the account's or another device's`() = runTest {
        // Given
        val lanes = lanes(linked = true)

        // When
        val answers = listOf(lanes.laneOf(MAILBOX_ID)!!.grants.delete(BLOB), lanes.laneOfMailbox(MAILBOX_DID).grants.delete(BLOB))

        // Then
        assertEquals(List(2) { BlobControlResult.Success(Unit) }, answers)
        assertTrue(mailboxControl.asked.isEmpty())
        assertTrue(control.asked.isEmpty())
    }

    @Test
    fun `should leave a chat that waits for its mailbox on a lane that asks nothing, as of a link that is down`() = runTest {
        // Given
        val lanes = lanes(linked = true, awaiting = DIRECT_ID)

        // When
        val lane = lanes.laneOf(DIRECT_ID)!!
        val answers = listOf(
            lane.grants.requestUpload(CT_SIZE, listOf(BlobTransport.RELAY)),
            lane.grants.requestDownload(BLOB, CT_SIZE, listOf(BlobTransport.RELAY)),
        )

        // Then - no account to dial or take a turn for, and no frame
        assertTrue(lane.mailbox)
        assertNull(lanes.accountOf(DIRECT_ID))
        answers.forEach { assertEquals(BlobControlFailure.NotSent(ControlResult.NotSent.Reason.NOT_CONNECTED), (it as BlobControlResult.Failed).failure) }
        assertTrue(mailboxControl.asked.isEmpty())
        assertTrue(control.asked.isEmpty())
        assertTrue(held.isEmpty())
    }

    @Test
    fun `should say a chat waits for its mailbox only at Maximum and only where this device has no DID`() = runTest {
        val none = object : DeviceReceiveDids by linkedDids {
            override suspend fun speakingAs(dids: List<String>) = emptyList<String>()
        }
        fun chats(maximum: Boolean, ownDids: DeviceReceiveDids, named: Boolean = false) = RoomMailboxChats(
            database.conversationDao(),
            mailboxDids,
            ownDids,
            maximum(maximum),
            object : PeerDevices by PeerDevices.None {
                override suspend fun rootNaming(did: String) = ROOT_DID.takeIf { named }
            },
        )
        // A DID of the linked device's own that is no mailbox, as one made below Maximum is
        val plain = object : DeviceReceiveDids by linkedDids {
            override suspend fun speakingAs(dids: List<String>) = dids.map { "did:peer:2.EzDevice" }
        }

        assertTrue(chats(maximum = true, none).awaitsMailbox(DIRECT_ID))
        assertTrue(chats(maximum = true, none).isMailboxChat(DIRECT_ID))
        assertFalse(chats(maximum = false, none).awaitsMailbox(DIRECT_ID))
        assertFalse(chats(maximum = true, linkedDids).awaitsMailbox(DIRECT_ID))
        assertFalse(chats(maximum = true, none).awaitsMailbox(WHISTLE_ID))
        assertFalse(chats(maximum = true, none).awaitsMailbox("missing"))
        assertTrue(chats(maximum = true, plain).awaitsMailbox(DIRECT_ID))
        assertFalse(chats(maximum = true, plain, named = true).awaitsMailbox(DIRECT_ID))
        assertFalse(chats(maximum = false, plain).awaitsMailbox(DIRECT_ID))
    }

    private fun maximum(on: Boolean) = object : MaxAnonymityMode {
        override fun isOn() = on

        override val isLevelChosen = true
    }

    private fun conversation(id: String, type: ConversationType, ownDid: String, peerDid: String, status: ConversationStatus = ConversationStatus.ACTIVE) = ConversationMapper.toEntity(
        Conversation(
            id = id,
            name = "Org",
            participants = listOf(participant(ownDid, true), participant(peerDid, false)),
            lastMessage = null,
            unreadCount = 0,
            isPinned = false,
            createdAt = 0L,
            updatedAt = 0L,
            type = type,
            status = status,
            avatarUrl = null,
        ),
    )

    private fun participant(did: String, isCurrentUser: Boolean) = Participant(
        userId = did,
        displayName = if (isCurrentUser) "Me" else "Org",
        avatarUrl = null,
        role = ParticipantRole.MEMBER,
        joinedAt = 0L,
        isCurrentUser = isCurrentUser,
    )

    @Test
    fun `should have no lane for a chat that is not on a mailbox, or is not there`() = runTest {
        val lanes = lanes()

        assertNull(lanes.laneOf(DIRECT_ID))
        assertNull(lanes.laneOf("missing"))
    }

    @Test
    fun `should ask a mailbox chat's grants and deletes on its mailbox link with no target, and the whistle control and main socket nothing`() = runTest {
        val lane = lanes().laneOf(MAILBOX_ID)!!

        lane.grants.requestUpload(CT_SIZE, listOf(BlobTransport.RELAY))
        lane.grants.requestDownload(BLOB, CT_SIZE, listOf(BlobTransport.RELAY))
        lane.grants.delete(BLOB)

        assertEquals(listOf(MAILBOX_DID, MAILBOX_DID, MAILBOX_DID), mailboxControl.asked.map { it.first })
        assertTrue(mailboxControl.asked.none { it.second.has("target") })
        assertTrue(control.asked.isEmpty())
    }

    @Test
    fun `should wait for a mailbox chat's link that is down, with the request sent nowhere else`() = runTest {
        mailboxControl.answers += ControlReply(ControlResult.NotSent(ControlResult.NotSent.Reason.NOT_CONNECTED), 0)

        val result = lanes().laneOf(MAILBOX_ID)!!.grants.requestUpload(CT_SIZE, listOf(BlobTransport.RELAY))

        assertEquals(BlobControlFailure.NotSent(ControlResult.NotSent.Reason.NOT_CONNECTED), (result as BlobControlResult.Failed).failure)
        assertEquals(com.nyx.nyxchat.data.attachments.control.BlobRetry.NEXT_CONNECTION, result.failure.retry)
        assertEquals(1, mailboxControl.asked.size)
        assertTrue(control.asked.isEmpty())
    }

    @Test
    fun `should send a mailbox chat's bytes on the mailbox DID's blob key, apart from its link's and a whistle's`() = runTest {
        val lanes = lanes()
        val target = BlobTarget.Relay("Zq3k_9LmNoPqRsTuVwXy12", "ls4mZPN6trddg7k7TcC_39Rly5d0VH5zWJ1BNJo8lEo")

        lanes.laneOf(MAILBOX_ID)!!.downloads.get(target, BLOB, CT_SIZE, 0, java.io.ByteArrayOutputStream())
        lanes.laneOf(MAILBOX_ID)!!.uploads.queryUpload(target, CT_SIZE)

        assertEquals(listOf("$MAILBOX_DID/blob"), keys.distinct())
        assertTrue(keys.isNotEmpty())
    }

    @Test
    fun `a mailbox chat's transfer holds its link while it runs, and a whistle's holds nothing`() = runTest {
        val lanes = lanes()
        val target = BlobTarget.Relay("Zq3k_9LmNoPqRsTuVwXy12", "ls4mZPN6trddg7k7TcC_39Rly5d0VH5zWJ1BNJo8lEo")

        lanes.laneOf(WHISTLE_ID)!!.uploads.queryUpload(target, CT_SIZE)
        assertTrue(held.isEmpty())

        lanes.laneOf(MAILBOX_ID)!!.uploads.queryUpload(target, CT_SIZE)
        assertTrue(held.isNotEmpty())
        assertEquals(listOf(MAILBOX_DID), held.distinct())
    }

    @Test
    fun `should leave a chat whose move to a mailbox is pending on the main lane until its own DID is the mailbox's`() = runTest {
        val lanes = lanes()
        database.conversationDao().insertConversation(conversation(MAILBOX_ID, ConversationType.DIRECT, "did:peer:2.EzOldOwn", MAILBOX_PEER_DID))
        assertNull(lanes.laneOf(MAILBOX_ID))

        // The peer confirmed the rebind: the participant is now the mailbox DID
        database.conversationDao().insertConversation(conversation(MAILBOX_ID, ConversationType.DIRECT, MAILBOX_DID, MAILBOX_PEER_DID))
        assertNotNull(lanes.laneOf(MAILBOX_ID))
    }

    @Test
    fun `should ask a whistle thread's grants on its own account with its organisation as target`() = runTest {
        val lane = lanes().laneOf(WHISTLE_ID)!!

        lane.grants.requestUpload(CT_SIZE, listOf(BlobTransport.RELAY))
        lane.grants.requestDownload(BLOB, CT_SIZE, listOf(BlobTransport.RELAY))

        assertEquals(listOf(WHISTLE_DID, WHISTLE_DID), control.asked.map { it.first })
        assertEquals(listOf(OPENER_DID, OPENER_DID), control.asked.map { it.second.getString("target") })
    }

    @Test
    fun `should name the thread DID after the accept has bound it, with the same lane`() = runTest {
        val lane = lanes().laneOf(WHISTLE_ID)!!
        lane.grants.requestUpload(CT_SIZE, listOf(BlobTransport.RELAY))

        // The accept: the organisation participant is now the thread DID
        database.conversationDao().insertConversation(conversation(WHISTLE_ID, ConversationType.WHISTLE, WHISTLE_DID, THREAD_DID))
        lane.grants.requestUpload(CT_SIZE, listOf(BlobTransport.RELAY))

        assertEquals(listOf(OPENER_DID, THREAD_DID), control.asked.map { it.second.getString("target") })
    }

    @Test
    fun `should keep the lanes of two whistle accounts apart`() = runTest {
        val lanes = lanes()

        lanes.laneOf(WHISTLE_ID)!!.grants.delete(BLOB)
        lanes.laneOf(OTHER_WHISTLE_ID)!!.grants.delete(BLOB)

        assertEquals(listOf(WHISTLE_DID, OTHER_WHISTLE_DID), control.asked.map { it.first })
    }

    @Test
    fun `should build the client of a transfer for the account's own isolation key`() = runTest {
        val lane = lanes().laneOf(WHISTLE_ID)!!

        // A relay PUT of a file that does not exist: the client is asked for before the file is read
        lane.downloads.get(BlobTarget.Relay("Zq3k_9LmNoPqRsTuVwXy12", "ls4mZPN6trddg7k7TcC_39Rly5d0VH5zWJ1BNJo8lEo"), BLOB, CT_SIZE, 0, java.io.ByteArrayOutputStream())

        assertEquals(listOf(WHISTLE_DID), keys.distinct())
        assertTrue(keys.isNotEmpty())
    }

    private suspend fun close(id: String, ownDid: String, peerDid: String) {
        database.conversationDao().insertConversation(conversation(id, ConversationType.WHISTLE, ownDid, peerDid, ConversationStatus.CLOSED))
    }

    @Test
    fun `should ask nothing of the link for a whistle thread that is closed, and nothing that wakes or dials it`() = runTest {
        // Given - a lane made while the whistle was open, which then closed
        val lane = lanes().laneOf(WHISTLE_ID)!!
        close(WHISTLE_ID, WHISTLE_DID, OPENER_DID)

        // When - the three requests a transfer or a delete would make
        val upload = lane.grants.requestUpload(CT_SIZE, listOf(BlobTransport.RELAY))
        val download = lane.grants.requestDownload(BLOB, CT_SIZE, listOf(BlobTransport.RELAY))
        val delete = lane.grants.delete(BLOB)

        // Then - none reached the link (a request to it makes the retired link anew and dials as the closed account)
        assertEquals(BlobControlFailure.InvalidRequest, (upload as BlobControlResult.Failed).failure)
        assertEquals(BlobControlFailure.InvalidRequest, (download as BlobControlResult.Failed).failure)
        assertEquals(BlobControlFailure.InvalidRequest, (delete as BlobControlResult.Failed).failure)
        assertTrue(control.asked.isEmpty())
    }

    @Test
    fun `should send no byte for a closed whistle, whatever target an item stored or grant it holds, and build no client`() = runTest {
        // Given - a lane made while the whistle was open, which then closed
        val lane = lanes().laneOf(WHISTLE_ID)!!
        close(WHISTLE_ID, WHISTLE_DID, OPENER_DID)
        val target = BlobTarget.Relay("Zq3k_9LmNoPqRsTuVwXy12", "ls4mZPN6trddg7k7TcC_39Rly5d0VH5zWJ1BNJo8lEo")

        // When - the calls of an upload resumed from its stored target and of a download on a held grant
        val query = lane.uploads.queryUpload(target, CT_SIZE)
        val put = lane.uploads.put(target, CT_SIZE, java.io.File("none"), 0, CT_SIZE)
        val get = lane.downloads.get(target, BLOB, CT_SIZE, 0, java.io.ByteArrayOutputStream())

        // Then - each is refused for good, and no Tor port was opened for the retired account
        assertEquals(BlobPutResult.Failed(BlobHttpFailure.Refused), query)
        assertEquals(BlobPutResult.Failed(BlobHttpFailure.Refused), put)
        assertEquals(BlobGetResult.Failed(BlobHttpFailure.Refused), get)
        assertTrue(keys.isEmpty())
    }

    @Test
    fun `should refuse the bytes of a whistle thread that was deleted, and still send those of the others`() = runTest {
        val lanes = lanes()
        val gone = lanes.laneOf(WHISTLE_ID)!!
        val other = lanes.laneOf(OTHER_WHISTLE_ID)!!
        database.conversationDao().deleteConversationById(WHISTLE_ID)
        val target = BlobTarget.Relay("Zq3k_9LmNoPqRsTuVwXy12", "ls4mZPN6trddg7k7TcC_39Rly5d0VH5zWJ1BNJo8lEo")

        val refused = gone.downloads.get(target, BLOB, CT_SIZE, 0, java.io.ByteArrayOutputStream())
        other.downloads.get(target, BLOB, CT_SIZE, 0, java.io.ByteArrayOutputStream())

        assertEquals(BlobGetResult.Failed(BlobHttpFailure.Refused), refused)
        assertEquals(listOf(OTHER_WHISTLE_DID), keys.distinct())
    }

    @Test
    fun `should give a thread that was closed before its lane was asked for a lane that refuses the same way`() = runTest {
        close(WHISTLE_ID, WHISTLE_DID, OPENER_DID)

        val lane = lanes().laneOf(WHISTLE_ID)!!
        val result = lane.grants.delete(BLOB)

        assertEquals(BlobControlFailure.InvalidRequest, (result as BlobControlResult.Failed).failure)
        assertTrue(control.asked.isEmpty())
    }

    @Test
    fun `should refuse the requests of a whistle thread that was deleted, and keep asking for the others`() = runTest {
        val lanes = lanes()
        val gone = lanes.laneOf(WHISTLE_ID)!!
        val other = lanes.laneOf(OTHER_WHISTLE_ID)!!
        database.conversationDao().deleteConversationById(WHISTLE_ID)

        val refused = gone.grants.delete(BLOB)
        other.grants.delete(BLOB)

        assertEquals(BlobControlFailure.InvalidRequest, (refused as BlobControlResult.Failed).failure)
        assertEquals(listOf(OTHER_WHISTLE_DID), control.asked.map { it.first })
    }

    @Test
    fun `should forget the judgement of blob_1 of every account when the lanes are cleared`() = runTest {
        // Given - two connections in a row that lack blob/1: the second is the permanent one
        val lanes = lanes()
        val lacking = ControlResult.NotSent(ControlResult.NotSent.Reason.FEATURE_NOT_LISTED)
        control.answers += ControlReply(lacking, 1)
        control.answers += ControlReply(lacking, 2)
        control.answers += ControlReply(lacking, 3)
        assertEquals(BlobControlFailure.FeatureMissing(permanent = false), (lanes.laneOf(WHISTLE_ID)!!.grants.delete(BLOB) as BlobControlResult.Failed).failure)
        assertEquals(BlobControlFailure.FeatureMissing(permanent = true), (lanes.laneOf(WHISTLE_ID)!!.grants.delete(BLOB) as BlobControlResult.Failed).failure)

        // When - the app locks or the person logs out, and the account's lane is asked for again
        lanes.clear()
        val result = lanes.laneOf(WHISTLE_ID)!!.grants.delete(BLOB)

        // Then - the earlier connections are not counted
        assertEquals(BlobControlFailure.FeatureMissing(permanent = false), (result as BlobControlResult.Failed).failure)
    }

    @Test
    fun `should say a whistle account that has no peer to ask for has no target`() = runTest {
        database.conversationDao().insertConversation(
            ConversationMapper.toEntity(
                Conversation(
                    id = WHISTLE_ID, name = "Org", participants = listOf(participant(WHISTLE_DID, true)), lastMessage = null, unreadCount = 0,
                    isPinned = false, createdAt = 0L, updatedAt = 0L, type = ConversationType.WHISTLE, status = ConversationStatus.ACTIVE, avatarUrl = null,
                ),
            ),
        )
        val lane = lanes().laneOf(WHISTLE_ID)
        assertNotNull(lane)

        val result = lane!!.grants.requestUpload(CT_SIZE, listOf(BlobTransport.RELAY))

        assertEquals(BlobControlFailure.InvalidRequest, (result as BlobControlResult.Failed).failure)
        assertTrue(control.asked.isEmpty())
    }
}
