package com.nyx.nyxchat.ui.selection

import com.nyx.nyxchat.domain.conversation.usecase.ChangeConversationsUseCase
import com.nyx.nyxchat.domain.conversation.usecase.DeleteConversationUseCase
import com.nyx.nyxchat.domain.devices.ChatSetups
import com.nyx.nyxchat.domain.devices.ObserveChatSetupUseCase
import com.nyx.nyxchat.domain.group.usecase.GetGroupMembersUseCase
import com.nyx.nyxchat.domain.group.usecase.ObserveGroupAdminUseCase
import com.nyx.nyxchat.domain.hidden.usecase.IsHiddenCodeSetUseCase
import com.nyx.nyxchat.domain.hidden.usecase.MatchHiddenCodeUseCase
import com.nyx.nyxchat.domain.hidden.usecase.SetHiddenCodeUseCase
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.GroupAdmin
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.whistle.ChatSpacing
import com.nyx.nyxchat.domain.whistle.usecase.CloseWhistleUseCase
import com.nyx.nyxchat.ui.error.ErrorHandler
import com.nyx.nyxchat.ui.security.PinStepUpTestKit
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.flowOf
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import kotlin.random.Random

/**
 * The collaborators of a list's [ConversationSelection], mocked, and a real
 * [ConversationSelectionFactory] over them: what the chat list, the Whistles list and the hidden
 * list view models are built with in their tests.
 */
class SelectionTestRig(dispatcher: CoroutineDispatcher, isCodeSet: Boolean = true, maximum: Boolean = false, notReady: Set<String> = emptySet()) {
    val deleteConversation: DeleteConversationUseCase = mock {
        onBlocking { invoke(any(), any(), anyOrNull()) } doReturn DeleteConversationUseCase.Result.Success
    }
    val closeWhistle: CloseWhistleUseCase = mock {
        onBlocking { invoke(any(), any()) } doReturn Result.Success(Unit)
    }
    val change: ChangeConversationsUseCase = mock()
    val isHiddenCodeSet: IsHiddenCodeSetUseCase = mock { onBlocking { invoke() } doReturn isCodeSet }
    val setHiddenCode: SetHiddenCodeUseCase = mock()
    val matchHiddenCode: MatchHiddenCodeUseCase = mock {
        onBlocking { invoke(any()) } doReturn false
        onBlocking { invoke(CODE) } doReturn true
    }
    val stepUpKit = PinStepUpTestKit()
    val errorHandler: ErrorHandler = mock()
    val groupMembers: GetGroupMembersUseCase = mock { on { invoke(any()) } doReturn flowOf(emptyList()) }
    val groupAdmin: ObserveGroupAdminUseCase = mock { on { invoke(any()) } doReturn flowOf(GroupAdmin()) }

    val factory = ConversationSelectionFactory(
        deleteConversation = deleteConversation,
        closeWhistle = closeWhistle,
        change = change,
        isHiddenCodeSet = isHiddenCodeSet,
        setHiddenCode = setHiddenCode,
        matchHiddenCode = matchHiddenCode,
        pinStepUp = stepUpKit.pinStepUp,
        errorHandler = errorHandler,
        globalModalManager = mock(),
        ioDispatcher = dispatcher,
        appScope = CoroutineScope(SupervisorJob() + dispatcher),
        spacing = ChatSpacing({ maximum }, Random(1)),
        groupMembers = groupMembers,
        groupAdmin = groupAdmin,
        chatSetup = ObserveChatSetupUseCase(
            object : ChatSetups {
                override fun observe(conversationId: String) = flowOf(null)
                override fun observeNotReady() = flowOf(notReady)
            },
        ),
    )

    companion object {
        /** The one code [matchHiddenCode] accepts. */
        const val CODE = "4821"
        const val WRONG_CODE = "9999"
    }
}

/** A conversation of [type] for the selection tests. */
fun selectionConversation(
    id: String,
    type: ConversationType = ConversationType.DIRECT,
    status: ConversationStatus = ConversationStatus.ACTIVE,
    unread: Int = 0,
    pinned: Boolean = false,
    muted: Boolean = false,
    hidden: Boolean = false,
    markedUnread: Boolean = false,
): Conversation = Conversation(
    id = id,
    name = id,
    participants = listOf(
        Participant(userId = "me", displayName = "Me", avatarUrl = null, role = ParticipantRole.OWNER, joinedAt = 0L, isCurrentUser = true),
        Participant(userId = "peer-$id", displayName = "Peer $id", avatarUrl = null, role = ParticipantRole.MEMBER, joinedAt = 0L, isCurrentUser = false),
    ),
    lastMessage = null,
    unreadCount = unread,
    isPinned = pinned,
    mutedUntil = if (muted) Long.MAX_VALUE else null,
    createdAt = 1_000L,
    updatedAt = 2_000L,
    type = type,
    status = status,
    avatarUrl = null,
    isHidden = hidden,
    markedUnread = markedUnread,
)
