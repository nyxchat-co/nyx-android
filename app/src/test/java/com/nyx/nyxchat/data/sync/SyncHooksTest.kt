package com.nyx.nyxchat.data.sync

import com.nyx.nyxchat.domain.chat.usecase.DeleteMessagesUseCase
import com.nyx.nyxchat.domain.chat.usecase.MarkMessagesAsReadParams
import com.nyx.nyxchat.domain.chat.usecase.MarkMessagesAsReadUseCase
import com.nyx.nyxchat.domain.control.usecase.FlushControlOutboxUseCase
import com.nyx.nyxchat.domain.control.usecase.SetContactNicknameUseCase
import com.nyx.nyxchat.domain.control.usecase.SetContactPictureUseCase
import com.nyx.nyxchat.domain.conversation.usecase.ChangeConversationsUseCase
import com.nyx.nyxchat.domain.conversation.usecase.DeleteConversationUseCase
import com.nyx.nyxchat.domain.conversation.usecase.SetConversationBlockedUseCase
import com.nyx.nyxchat.domain.conversation.usecase.SetConversationMutedUseCase
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.repository.ContactRepository
import com.nyx.nyxchat.domain.repository.ControlFlushSummary
import com.nyx.nyxchat.domain.repository.ControlOutboxRepository
import com.nyx.nyxchat.domain.repository.ConversationLeftovers
import com.nyx.nyxchat.domain.repository.DeleteForMeResult
import com.nyx.nyxchat.domain.repository.MessageDeletionRepository
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.sync.SentSync
import com.nyx.nyxchat.domain.tor.FakeMediatorRouteRepository
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.tor.usecase.SetPrivacyLevelUseCase
import com.nyx.nyxchat.domain.user.ProfilePictureRepository
import com.nyx.nyxchat.domain.user.usecase.SetProfilePictureUseCase
import com.nyx.nyxchat.domain.user.usecase.SetShareAvatarUseCase
import com.nyx.nyxchat.domain.user.usecase.UpdateDisplayNameUseCase
import com.nyx.nyxchat.domain.wake.FakeStayConnectedRepository
import com.nyx.nyxchat.domain.wake.usecase.SetStayConnectedUseCase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/** The use cases tell the sync outbox what changed, after the local change and not before. */
class SyncHooksTest {

    private val sync: SentSync = mock()
    private val messages: MessageRepository = mock()

    @Test
    fun `a mute, a block, a pin, an archive and a nickname each report their chat`() = runTest {
        SetConversationMutedUseCase(messages, sync)("c1", 5L)
        SetConversationBlockedUseCase(messages, mock(), sync)("c2", true)
        ChangeConversationsUseCase(messages, sync).apply {
            pin(listOf("c3"), true)
            archive(listOf("c4"), true)
            mute(listOf("c5"), null)
        }
        SetContactNicknameUseCase(mock<ContactRepository>(), CoroutineScope(Dispatchers.Unconfined), sync)("c6", "Ana")

        for (id in listOf("c1", "c2", "c3", "c4", "c5", "c6")) verify(sync).conversationsChanged(listOf(id))
    }

    @Test
    fun `opening a chat and marking it read each report a read up to now`() = runTest {
        whenever(messages.getMessage("m1")).thenReturn(Message.createTextMessage("c1", "p", "a").copy(id = "m1", wireId = "w1"))
        MarkMessagesAsReadUseCase(messages, sync)(MarkMessagesAsReadParams("c1", listOf("m1"), wholeConversation = true))
        ChangeConversationsUseCase(messages, sync).markRead(listOf("c2"))

        verify(sync).read(eq("c1"), any(), eq(listOf("w1")))
        verify(sync).read(eq("c2"), any(), eq(emptyList()))
    }

    @Test
    fun `reading by ids reports a read up to the newest message marked, not up to now, and names them`() = runTest {
        whenever(messages.getMessage("m1")).thenReturn(Message.createTextMessage("c3", "p", "a").copy(id = "m1", wireId = "w1", timestamp = 1_000L))
        whenever(messages.getMessage("m2")).thenReturn(Message.createTextMessage("c3", "p", "b").copy(id = "m2", wireId = "w2", timestamp = 3_000L))

        MarkMessagesAsReadUseCase(messages, sync)(MarkMessagesAsReadParams("c3", listOf("m2", "m1", "gone")))

        verify(sync).read("c3", 3_000L, listOf("w1", "w2"))
    }

    @Test
    fun `a new name reports the settings with that name, and a name that was refused or is the same does not`() = runTest {
        val outbox: ControlOutboxRepository = mock()
        whenever(outbox.displayName()).thenReturn("Old")
        whenever(outbox.setDisplayName("Ana")).thenReturn(true)
        whenever(outbox.setDisplayName("Old")).thenReturn(true)
        whenever(outbox.flush(anyOrNull())).doSuspendableAnswer { awaitCancellation() }
        val useCase = UpdateDisplayNameUseCase(outbox, FlushControlOutboxUseCase(outbox), CoroutineScope(Dispatchers.Unconfined), dagger.Lazy { sync })

        useCase(UpdateDisplayNameUseCase.Params("Ana"))
        useCase(UpdateDisplayNameUseCase.Params(" "))
        useCase(UpdateDisplayNameUseCase.Params("Old"))

        verify(sync, times(1)).settingsChanged(anyOrNull(), anyOrNull())
        verify(sync).settingsChanged("Ana", null)
    }

    @Test
    fun `a level the person chose reports the settings with that level, a level taken over from another device or the same level does not`() = runTest {
        val routes = FakeMediatorRouteRepository().apply { startAt(PrivacyLevel.STANDARD) }
        val useCase = SetPrivacyLevelUseCase(routes, mock(), SetStayConnectedUseCase(FakeStayConnectedRepository()), dagger.Lazy { sync })

        useCase.takeOver(PrivacyLevel.TOR)
        useCase(PrivacyLevel.TOR)
        verify(sync, never()).settingsChanged(anyOrNull(), anyOrNull())

        useCase(PrivacyLevel.MAXIMUM)
        verify(sync, times(1)).settingsChanged(anyOrNull(), anyOrNull())
        verify(sync).settingsChanged(null, "maximum")
    }

    @Test
    fun `a chat deleted for everyone reports the chat-delete, and a chat deleted for me does not`() = runTest {
        val direct = Conversation("d1", null, emptyList(), null, 0, false, 0L, 0L, ConversationType.DIRECT, ConversationStatus.ACTIVE, null)
        whenever(messages.getConversationById("d1")).thenReturn(direct)
        whenever(messages.getConversationById("d2")).thenReturn(direct.copy(id = "d2"))
        val deletions: MessageDeletionRepository = mock()
        whenever(deletions.leftoversOf(any())).thenReturn(ConversationLeftovers(emptyList(), false))
        val useCase = DeleteConversationUseCase(messages, mock(), mock(), deletions, FlushControlOutboxUseCase(mock()), CoroutineScope(Dispatchers.Unconfined), dagger.Lazy { sync })

        useCase("d1", forEveryone = true)
        useCase("d2")

        verify(sync).chatDeleted("d1")
        verify(sync, never()).chatDeleted("d2")
    }

    @Test
    fun `a delete for me reports the wire ids it read before the rows went`() = runTest {
        val deletions: MessageDeletionRepository = mock()
        whenever(deletions.deleteForMe("c1", listOf("m1"))).thenReturn(DeleteForMeResult(1, 0))
        whenever(sync.wireIdsOf("c1", listOf("m1"))).thenReturn(listOf("w1"))

        DeleteMessagesUseCase(deletions, FlushControlOutboxUseCase(mock()), CoroutineScope(Dispatchers.Unconfined), sync).forMe("c1", listOf("m1"))

        verify(sync).localDelete("c1", listOf("w1"))
    }

    @Test
    fun `a delete that removed nothing reports nothing`() = runTest {
        val deletions: MessageDeletionRepository = mock()
        whenever(deletions.deleteForMe("c1", listOf("m1"))).thenReturn(DeleteForMeResult(0, 1))

        DeleteMessagesUseCase(deletions, FlushControlOutboxUseCase(mock()), CoroutineScope(Dispatchers.Unconfined), sync).forMe("c1", listOf("m1"))

        verify(sync, never()).localDelete(any(), any())
    }

    @Test
    fun `a picture set here, ours or a contact's, is reported to our other devices`() = runTest {
        val jpeg = byteArrayOf(1)
        val pictures: ProfilePictureRepository = mock { onBlocking { makeFrom("uri") } doReturn jpeg }
        // The contacts' frames take for ever: our own devices are told first
        val repository: ControlOutboxRepository = mock {
            onBlocking { setAvatar(jpeg) } doReturn true
            onBlocking { flush(anyOrNull()) } doSuspendableAnswer { awaitCancellation() }
        }
        val scope = CoroutineScope(Dispatchers.Unconfined)

        SetProfilePictureUseCase(pictures, repository, FlushControlOutboxUseCase(repository), scope, sync)("uri")
        SetContactPictureUseCase(pictures, mock(), scope, sync)("c1", "uri")

        verify(sync).pictureChanged(null)
        verify(sync).pictureChanged("c1")
    }

    @Test
    fun `a chat marked unread and a picture switched off for a contact are reported as such, and switching on is not`() = runTest {
        val repository: ControlOutboxRepository = mock {
            onBlocking { setShareAvatar(any(), any()) } doReturn true
            onBlocking { flush(anyOrNull()) } doSuspendableAnswer { awaitCancellation() }
        }
        val share = SetShareAvatarUseCase(repository, FlushControlOutboxUseCase(repository), CoroutineScope(Dispatchers.Unconfined), sync)

        ChangeConversationsUseCase(mock(), sync).markUnread(listOf("c1"), true)
        share("c1", false)
        share("c2", true)

        verify(sync).conversationsChanged(listOf("c1"), unread = true)
        verify(sync).conversationsChanged(listOf("c1"), shareAvatar = false)
        verify(sync, never()).conversationsChanged(eq(listOf("c2")), anyOrNull(), anyOrNull())
    }

    @Test
    fun `a control outbox pass behind a user frame lets the owed items leave behind it`() = runTest {
        val repository: ControlOutboxRepository = mock()
        whenever(repository.flush()).thenReturn(ControlFlushSummary(0, 0, 0))

        FlushControlOutboxUseCase(repository, dagger.Lazy { sync })()

        verify(sync).userFrame()
        verify(sync, never()).flush()
    }

    @Test
    fun `the control outbox pass at a connect flushes every owed item`() = runTest {
        val repository: ControlOutboxRepository = mock()
        whenever(repository.flush()).thenReturn(ControlFlushSummary(0, 0, 0))

        FlushControlOutboxUseCase(repository, dagger.Lazy { sync }).atConnect()

        verify(sync).flush()
    }

    @Test
    fun `a session that arrives sends the control frames and no sync item`() = runTest {
        val repository: ControlOutboxRepository = mock()
        whenever(repository.flush()).thenReturn(ControlFlushSummary(0, 0, 0))

        FlushControlOutboxUseCase(repository, dagger.Lazy { sync }).sessionReady()

        verify(sync, never()).flush()
        verify(sync, never()).userFrame()
    }
}
