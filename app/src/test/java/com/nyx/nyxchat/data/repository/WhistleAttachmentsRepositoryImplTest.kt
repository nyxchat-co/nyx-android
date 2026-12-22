package com.nyx.nyxchat.data.repository

import androidx.room.Room
import com.nyx.nyxchat.data.attachments.PeerFeaturesCodec
import com.nyx.nyxchat.data.attachments.transfer.testItem
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.MessageEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.PeerAttachmentSupport
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * [WhistleAttachmentsRepositoryImpl] (`docs/protocols/attachments.md`) over the test tables: the
 * thread's record from its accept, read back as what the organisation takes, now and as a flow;
 * the record going with its conversation; and whether the source has sent an image there.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class WhistleAttachmentsRepositoryImplTest {

    private lateinit var database: TestAppDatabase
    private lateinit var repository: WhistleAttachmentsRepositoryImpl

    @Before
    fun setUp() = runTest {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = repository()
        database.conversationDao().insertConversation(whistle(WHISTLE_ID))
    }

    private fun repository() = WhistleAttachmentsRepositoryImpl(
        whistleFeaturesDao = database.whistleFeaturesDao(),
        attachmentDao = database.attachmentDao(),
        conversationDao = database.conversationDao(),
        codec = PeerFeaturesCodec(),
    )

    @After
    fun tearDown() {
        database.close()
    }

    // the accept

    @Test
    fun `should take from the accept the kinds and size its organisation receives`() = runTest {
        // When
        repository.storeFromAccept(WHISTLE_ID, accept(attachments = ORG_ATTACHMENTS))

        // Then
        assertEquals(
            PeerAttachmentSupport.Supported(setOf(AttachmentKind.IMAGE, AttachmentKind.VOICE, AttachmentKind.FILE), 104_857_600L),
            repository.support(WHISTLE_ID),
        )
    }

    @Test
    fun `should record that the organisation takes nothing from an accept with no attachments or with broken members`() = runTest {
        val accepts = listOf(
            accept(),
            accept(features = JSONArray()),
            accept(features = JSONArray().put("attachments/1")),
            accept(features = "attachments/1"),
            accept(attachments = JSONObject().put("send", JSONArray()).put("receive", JSONArray().put("image")).put("max_bytes", -1)),
        )
        accepts.forEach { body ->
            // When
            repository.storeFromAccept(WHISTLE_ID, body)

            // Then
            assertEquals("$body", PeerAttachmentSupport.Unsupported, repository.support(WHISTLE_ID))
        }
    }

    @Test
    fun `should read nothing stored as unknown`() = runTest {
        assertEquals(PeerAttachmentSupport.Unknown, repository.support(WHISTLE_ID))
    }

    @Test
    fun `should skip a kind this build does not know`() = runTest {
        // When
        repository.storeFromAccept(WHISTLE_ID, accept(attachments = JSONObject().put("send", JSONArray()).put("receive", JSONArray().put("hologram").put("voice")).put("max_bytes", 1_000)))

        // Then
        assertEquals(PeerAttachmentSupport.Supported(setOf(AttachmentKind.VOICE), 1_000L), repository.support(WHISTLE_ID))
    }

    // as a flow, and its lifetime

    @Test
    fun `should emit the record as it changes`() = runTest {
        // Given - a collector that has seen the thread with nothing stored
        val subscribed = CompletableDeferred<Unit>()
        val seen = async { repository.observeSupport(WHISTLE_ID).onEach { subscribed.complete(Unit) }.take(2).toList() }
        subscribed.await()

        // When
        repository.storeFromAccept(WHISTLE_ID, accept(attachments = ORG_ATTACHMENTS))

        // Then
        assertEquals(
            listOf(PeerAttachmentSupport.Unknown, PeerAttachmentSupport.Supported(setOf(AttachmentKind.IMAGE, AttachmentKind.VOICE, AttachmentKind.FILE), 104_857_600L)),
            seen.await(),
        )
        assertTrue(repository.observeSupport(WHISTLE_ID).first() is PeerAttachmentSupport.Supported)
    }

    @Test
    fun `should go with its conversation`() = runTest {
        // Given
        repository.storeFromAccept(WHISTLE_ID, accept(attachments = ORG_ATTACHMENTS))

        // When
        database.conversationDao().deleteConversationById(WHISTLE_ID)

        // Then
        assertNull(database.whistleFeaturesDao().get(WHISTLE_ID))
    }

    // the source's first image

    @Test
    fun `should tell whether the source has sent an image in the thread, in any state`() = runTest {
        // Given - the organisation's image, and the source's own file
        message("org-message", senderId = THREAD_DID)
        database.attachmentDao().insertAttachments(listOf(testItem("org-item", "org-message", TransferState.REMOTE).copy(kind = AttachmentKind.IMAGE.name)))
        message("source-file", senderId = OUR_WHISTLE_DID)
        database.attachmentDao().insertAttachments(listOf(testItem("source-file-item", "source-file", TransferState.UPLOADED)))

        // Then - neither is an image the source sent
        assertFalse(repository.hasSentImage(WHISTLE_ID))

        // When - the source's first photo, still being prepared
        message("source-photo", senderId = OUR_WHISTLE_DID)
        database.attachmentDao().insertAttachments(listOf(testItem("source-photo-item", "source-photo", TransferState.PREPARING).copy(kind = AttachmentKind.IMAGE.name)))

        // Then
        assertTrue(repository.hasSentImage(WHISTLE_ID))
        assertFalse(repository.hasSentImage("no-such-conversation"))
    }

    private suspend fun message(id: String, senderId: String) {
        database.messageDao().insertMessage(
            MessageEntity(
                id = id,
                wireId = id,
                conversationId = WHISTLE_ID,
                senderId = senderId,
                content = "",
                timestamp = 1_000,
                status = MessageStatus.SENT.name,
                type = MessageType.IMAGE.name,
            ),
        )
    }

    private fun accept(features: Any? = null, attachments: JSONObject? = null) = JSONObject().apply {
        put("org_id", "org_demo_news")
        put("nonce", "nonce")
        put("thread_id", "wh_01J")
        put("org_name", "Demo News")
        put("auto_reply", "Thanks")
        when {
            features != null -> put("features", features)
            attachments != null -> put("features", JSONArray().put("attachments/1"))
        }
        attachments?.let { put("attachments", it) }
    }

    private fun features(attachments: JSONObject) = JSONObject().put("features", JSONArray().put("attachments/1")).put("attachments", attachments)

    private fun whistle(
        id: String,
        status: ConversationStatus = ConversationStatus.ACTIVE,
        organisationDid: String = THREAD_DID,
        type: ConversationType = ConversationType.WHISTLE,
    ) = ConversationMapper.toEntity(
        Conversation(
            id = id,
            name = "Demo News",
            participants = listOf(
                Participant(OUR_WHISTLE_DID, "Me", null, ParticipantRole.MEMBER, 0L, isCurrentUser = true),
                Participant(organisationDid, "Demo News", null, ParticipantRole.MEMBER, 0L, isCurrentUser = false),
            ),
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

    private companion object {
        const val WHISTLE_ID = "whistle-1"
        const val OUR_WHISTLE_DID = "did:peer:2.EzOurWhistleDid"
        const val THREAD_DID = "did:peer:2.EzOrganisationThreadDid"
        const val OPENER_DID = "did:peer:2.EzOrganisationOpenerDid"

        /** The accept members of docs/protocols/attachments.md. */
        val ORG_ATTACHMENTS: JSONObject
            get() = JSONObject()
                .put("send", JSONArray().put("image"))
                .put("receive", JSONArray().put("image").put("voice").put("file"))
                .put("max_bytes", 104_857_600L)
    }
}
