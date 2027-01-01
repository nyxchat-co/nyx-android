package com.nyx.nyxchat.ui.chat

import com.nyx.nyxchat.domain.devices.ChatSetup
import com.nyx.nyxchat.domain.model.AvatarRef
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.GroupAdmin
import com.nyx.nyxchat.domain.model.GroupMember
import com.nyx.nyxchat.domain.model.MessageText
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.model.PendingConnectionState
import com.nyx.nyxchat.ui.components.AvatarGradient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The chat header's title and image, derived from the conversation row alone, and the composer's
 * draft rules.
 *
 * A whistle has no "other participant" in the DIRECT sense, so its header reads the organisation
 * the row was opened with. Before this, a whistle header fell through to "Unknown User".
 *
 * A whistle thread also caps each message at 16 000 characters of the body that leaves, U+0000
 * removed (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet"); other chats have no character cap. The byte budget every chat
 * text is held to is checked when Send is pressed, so it shows no counter and hides no Send button.
 *
 * A closed whistle and a group we left take nothing more, so their composer leaves the screen;
 * every other chat, a pending whistle included, keeps one. No chat has a composer until its conversation row has
 * loaded, since only the row says whether one belongs there.
 */
class ChatUiStateTest {

    @Test
    fun `the composer asks for an incognito keyboard by the setting at Standard and always at Medium and Maximum`() {
        assertFalse(ChatUiState(incognitoKeyboard = false, torForAll = false).incognitoComposer)
        assertTrue(ChatUiState(incognitoKeyboard = true, torForAll = false).incognitoComposer)
        assertTrue(ChatUiState(incognitoKeyboard = false, torForAll = true).incognitoComposer)
    }

    @Test
    fun `the note to self has no header name of its own, so the screen names it`() {
        val state = ChatUiState(conversation = Conversation.noteToSelf(id = "note-1"))

        assertTrue(state.isNoteToSelf)
        assertNull(state.headerTitle)
        assertFalse(ChatUiState(conversation = whistle()).isNoteToSelf)
    }

    @Test
    fun `the note to self keeps its composer and takes a message, with no connection to wait for`() {
        val state = ChatUiState(conversation = Conversation.noteToSelf(id = "note-1"))

        assertTrue(state.showsComposer)
        assertTrue(state.canSendMessage)
        assertTrue(state.canReply)
    }

    @Test
    fun `a draft can be scheduled in a direct chat and a group, not in a whistle thread or the note to self`() {
        val draft = "hello"

        assertTrue(ChatUiState(conversation = chatOf(), messageInput = draft).canScheduleDraft)
        assertTrue(ChatUiState(conversation = chatOf(ConversationType.GROUP), messageInput = draft).canScheduleDraft)
        assertFalse(ChatUiState(conversation = whistle(), messageInput = draft).canScheduleDraft)
        assertFalse(ChatUiState(conversation = Conversation.noteToSelf(id = "note-1"), messageInput = draft).canScheduleDraft)
        assertFalse("nothing to schedule", ChatUiState(conversation = chatOf()).canScheduleDraft)
        assertFalse("no chat loaded", ChatUiState(messageInput = draft).canScheduleDraft)
    }

    private fun chatOf(type: ConversationType = ConversationType.DIRECT) = Conversation(
        id = "direct-1",
        name = "Bob",
        participants = emptyList(),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 0,
        updatedAt = 0,
        type = type,
        status = ConversationStatus.ACTIVE,
        avatarUrl = null,
    )

    @Test
    fun `whistle header shows the organisation name from the row`() {
        val state = ChatUiState(conversation = whistle())

        assertEquals(ORG_NAME, state.headerTitle)
    }

    @Test
    fun `whistle header keeps the organisation after accept rebinds its participant to the thread DID`() {
        val state = ChatUiState(
            conversation = whistle(participants = listOf(self(), organisation(userId = THREAD_DID))),
        )

        assertEquals(ORG_NAME, state.headerTitle)
    }

    @Test
    fun `whistle header falls back to the organisation participant when the row name is blank`() {
        val state = ChatUiState(conversation = whistle(name = "  "))

        assertEquals(ORG_NAME, state.headerTitle)
    }

    @Test
    fun `whistle header is null when nothing names the organisation`() {
        // Null rather than the domain's untranslated "Unknown": the screen supplies its own
        // localized fallback.
        val state = ChatUiState(conversation = whistle(name = null, participants = listOf(self())))

        assertNull(state.headerTitle)
    }

    @Test
    fun `whistle header carries the organisation logo url`() {
        val state = ChatUiState(conversation = whistle(avatarUrl = LOGO_URL))

        assertEquals(LOGO_URL, state.headerLogoUrl)
    }

    @Test
    fun `direct header keeps the other participant and carries no logo`() {
        val state = ChatUiState(
            conversation = conversation(
                type = ConversationType.DIRECT,
                name = null,
                participants = listOf(self(), person("did:peer:2.alice", "Alice Johnson")),
                // Set defensively: only a whistle's row url is an organisation logo.
                avatarUrl = LOGO_URL,
            ),
        )

        assertEquals("Alice Johnson", state.headerTitle)
        assertNull(state.headerLogoUrl)
    }

    @Test
    fun `group header keeps the group name and carries no logo`() {
        val state = ChatUiState(
            conversation = conversation(
                type = ConversationType.GROUP,
                name = "Release crew",
                participants = listOf(self(), person("did:peer:2.mark", "Mark Anderson")),
                avatarUrl = LOGO_URL,
            ),
        )

        assertEquals("Release crew", state.headerTitle)
        assertNull(state.headerLogoUrl)
    }

    @Test
    fun `header is empty while the conversation loads`() {
        val state = ChatUiState(conversation = null)

        assertNull(state.headerTitle)
        assertNull(state.headerLogoUrl)
    }

    // Composer draft

    @Test
    fun `message limit is 16 000 for a whistle and absent elsewhere`() {
        assertEquals(16_000, ChatUiState(conversation = whistle()).messageLimit)
        assertNull(ChatUiState(conversation = direct()).messageLimit)
        assertNull(ChatUiState(conversation = group()).messageLimit)
        assertNull(ChatUiState(conversation = null).messageLimit)
    }

    @Test
    fun `message character count ignores U+0000 and surrounding whitespace`() {
        assertEquals(2, ChatUiState(conversation = whistle(), messageInput = "  \u0000hi\u0000  ").messageCharacterCount)
        assertEquals(0, ChatUiState(conversation = whistle(), messageInput = "\u0000").messageCharacterCount)
        assertEquals(0, ChatUiState(conversation = whistle(), messageInput = "\u0000 \n\u0000").messageCharacterCount)
        assertEquals(0, ChatUiState(conversation = whistle(), messageInput = "").messageCharacterCount)
    }

    @Test
    fun `message character count keeps the space a leading U+0000 shields from trimming`() {
        // The row is trimmed as typed and loses its U+0000 only when packed, so " hi" leaves.
        val state = ChatUiState(conversation = whistle(), messageInput = "\u0000 hi")

        assertEquals(3, state.messageCharacterCount)
    }

    @Test
    fun `a whistle draft is over the limit only past 16 000 characters`() {
        val atLimit = ChatUiState(conversation = whistle(), messageInput = "x".repeat(MessageText.MAX_WHISTLE_TEXT_LENGTH))
        val overLimit = ChatUiState(conversation = whistle(), messageInput = "x".repeat(MessageText.MAX_WHISTLE_TEXT_LENGTH + 1))

        assertFalse(atLimit.isMessageOverLimit)
        assertTrue(atLimit.canSendDraft)
        assertTrue(overLimit.isMessageOverLimit)
        assertFalse(overLimit.canSendDraft)
    }

    @Test
    fun `a direct draft is never over a limit`() {
        val state = ChatUiState(conversation = direct(), messageInput = "x".repeat(MessageText.MAX_WHISTLE_TEXT_LENGTH + 1))

        assertFalse(state.isMessageOverLimit)
        assertTrue(state.canSendDraft)
    }

    @Test
    fun `should keep Send available and show no counter for a direct or group draft over the chat budget`() {
        // The chat budget is told only when Send is pressed, so Send has to stay reachable
        val overBudget = "x".repeat(MessageText.MAX_CHAT_TEXT_BYTES + 1)

        listOf(direct(), group()).forEach { conversation ->
            val state = ChatUiState(conversation = conversation, messageInput = overBudget)

            assertTrue("${conversation.type}", state.canSendDraft)
            assertFalse("${conversation.type}", state.isMessageOverLimit)
            assertNull("${conversation.type}", state.messageLimit)
        }
    }

    @Test
    fun `a draft of nothing but U+0000 and whitespace cannot be sent`() {
        assertFalse(ChatUiState(conversation = direct(), messageInput = "").canSendDraft)
        assertFalse(ChatUiState(conversation = direct(), messageInput = "  \n").canSendDraft)
        assertFalse(ChatUiState(conversation = direct(), messageInput = "\u0000").canSendDraft)
        assertFalse(ChatUiState(conversation = whistle(), messageInput = "\u0000 \u0000").canSendDraft)
        assertTrue(ChatUiState(conversation = direct(), messageInput = "\u0000a").canSendDraft)
    }

    // Composer visibility

    @Test
    fun `a closed whistle has no composer`() {
        // E2E finding L1: the pill and the "N / 16000" counter stayed on screen and took no input.
        val state = ChatUiState(conversation = whistle(status = ConversationStatus.CLOSED))

        assertTrue(state.isWhistleClosed)
        assertFalse(state.showsComposer)
    }

    @Test
    fun `an open whistle keeps its composer`() {
        val state = ChatUiState(conversation = whistle(status = ConversationStatus.ACTIVE))

        assertTrue(state.showsComposer)
        assertTrue(state.canSendMessage)
    }

    @Test
    fun `a pending whistle keeps its composer but it takes no input`() {
        // Acceptance opens it, so it stays in place, disabled, under the pending banner.
        val state = ChatUiState(conversation = whistle(status = ConversationStatus.PENDING))

        assertTrue(state.showsComposer)
        assertFalse(state.canSendMessage)
    }

    @Test
    fun `a connection the other person has not accepted keeps its composer but takes no input, waiting or expired`() {
        // The scanner's side: nothing sent before the INVITE-ACCEPT would reach a conversation on the other device
        val waiting = ChatUiState(conversation = direct(ConversationStatus.PENDING).copy(createdAt = System.currentTimeMillis()))
        val expired = ChatUiState(conversation = direct(ConversationStatus.PENDING).copy(createdAt = 0L))

        assertEquals(PendingConnectionState.WAITING, waiting.pendingConnection)
        assertEquals(PendingConnectionState.EXPIRED, expired.pendingConnection)
        assertTrue(waiting.showsComposer)
        assertFalse(waiting.canSendMessage)
        assertFalse(expired.canSendMessage)
    }

    @Test
    fun `a build the mediator refuses keeps the composer on screen but takes no input, and no reply`() {
        val state = ChatUiState(conversation = direct(ConversationStatus.ACTIVE), updateRequired = true)

        assertTrue(state.showsComposer)
        assertFalse(state.canSendMessage)
        assertFalse(state.canReply)
    }

    @Test
    fun `a failed message can still be retried while the build is refused, since the retry is held`() {
        val state = ChatUiState(conversation = direct(ConversationStatus.ACTIVE), updateRequired = true)

        assertTrue(state.canRetrySend)
    }

    @Test
    fun `an accepted connection has no pending state and takes input`() {
        val state = ChatUiState(conversation = direct(ConversationStatus.ACTIVE))

        assertNull(state.pendingConnection)
        assertTrue(state.canSendMessage)
    }

    @Test
    fun `direct chats keep their composer in every status, groups until we leave`() {
        // CLOSED means nothing for a direct chat; it stays PENDING until the other person accepts
        // and has always been writable meanwhile. A group is CLOSED once we left it.
        ConversationStatus.entries.forEach { status ->
            assertTrue("direct $status", ChatUiState(conversation = direct(status)).showsComposer)
        }
        assertTrue(ChatUiState(conversation = group(ConversationStatus.ACTIVE)).showsComposer)
        assertTrue(ChatUiState(conversation = group(ConversationStatus.PENDING)).showsComposer)
    }

    @Test
    fun `a group we left has no composer and takes no input`() {
        val state = ChatUiState(conversation = group(ConversationStatus.CLOSED))

        assertTrue(state.isGroupLeft)
        assertFalse(state.isWhistleClosed)
        assertFalse(state.showsComposer)
        assertFalse(state.canSendMessage)
    }

    // Leaving a group

    @Test
    fun `a chat that is not set up on this device has no composer, no reply and no retry`() {
        for (setup in ChatSetup.entries) {
            val state = ChatUiState(conversation = chatOf(), chatSetup = setup)

            assertEquals("$setup", listOf(false, false, false, false), listOf(state.showsComposer, state.canSendMessage, state.canReply, state.canRetrySend))
        }
    }

    @Test
    fun `leaving is offered on an active group only`() {
        assertTrue(ChatUiState(conversation = group(ConversationStatus.ACTIVE)).canLeaveGroup)
        assertFalse(ChatUiState(conversation = group(ConversationStatus.CLOSED)).canLeaveGroup)
        assertFalse(ChatUiState(conversation = group(ConversationStatus.PENDING)).canLeaveGroup)
        assertFalse(ChatUiState(conversation = direct()).canLeaveGroup)
        assertFalse(ChatUiState(conversation = whistle(status = ConversationStatus.ACTIVE)).canLeaveGroup)
        assertFalse(ChatUiState(conversation = null).canLeaveGroup)
    }

    @Test
    fun `leaving is not offered again while a leave is under way`() {
        assertFalse(ChatUiState(conversation = group(), isLeavingGroup = true).canLeaveGroup)
    }

    @Test
    fun `only a group we left reads as left`() {
        assertFalse(ChatUiState(conversation = group(ConversationStatus.ACTIVE)).isGroupLeft)
        assertFalse(ChatUiState(conversation = whistle(status = ConversationStatus.CLOSED)).isGroupLeft)
        assertFalse(ChatUiState(conversation = direct(ConversationStatus.CLOSED)).isGroupLeft)
    }

    @Test
    fun `there is no composer until the conversation loads`() {
        // The chat data observation's stateIn initial value clears both loading flags before any
        // row arrives, so the flags alone cannot say whether the row is there yet.
        assertFalse(ChatUiState().showsComposer)
        assertFalse(ChatUiState(conversation = null).showsComposer)
        assertFalse(
            ChatUiState(conversation = null, isLoadingConversation = true, isLoadingMessages = true).showsComposer,
        )
        assertFalse(
            ChatUiState(conversation = null, isLoadingConversation = false, isLoadingMessages = false).showsComposer,
        )
    }

    @Test
    fun `a loaded conversation shows its composer even while its messages still load`() {
        assertTrue(ChatUiState(conversation = direct(), isLoadingMessages = true).showsComposer)
    }

    @Test
    fun `received items may leave a direct or group chat, never a whistle, and nothing before the row loads`() {
        assertTrue(ChatUiState(conversation = direct()).canExportAttachments)
        assertTrue(ChatUiState(conversation = group()).canExportAttachments)
        assertFalse(ChatUiState(conversation = whistle()).canExportAttachments)
        assertFalse(ChatUiState(conversation = null).canExportAttachments)
    }

    @Test
    fun `a member who left keeps their name on old messages but is not listed as a member`() {
        // Given Carol left: the member table's current rows and the participants no longer name
        // her, the group's senders still do
        val state = ChatUiState(
            conversation = group(),
            groupMembers = listOf(GroupMember("Current User", "did:peer:2.self"), GroupMember("Alice", "did:peer:2.alice")),
            groupSenders = listOf(
                GroupMember("Current User", "did:peer:2.self"),
                GroupMember("Alice", "did:peer:2.alice"),
                GroupMember("Carol", "did:peer:2.carol"),
            ),
        )

        assertEquals("Carol", state.senderNameFor("did:peer:2.carol"))
        assertEquals(listOf("did:peer:2.self", "did:peer:2.alice"), state.members.map { it.groupDid })
    }

    @Test
    fun `a nickname names the person in a direct chat and in a group, and our row has our picture`() {
        val direct = direct()
        val peer = direct.participants.first { !it.isCurrentUser }.userId
        val own = direct.participants.first { it.isCurrentUser }.userId
        assertEquals("Mum", ChatUiState(conversation = direct.copy(nickname = "Mum")).senderNameFor(peer))
        assertEquals("Current User", ChatUiState(conversation = direct.copy(nickname = "Mum")).senderNameFor(own))

        val state = ChatUiState(
            conversation = group().copy(memberNicknames = mapOf("did:peer:2.alice" to "Mum")),
            groupMembers = listOf(
                GroupMember("Current User", "did:peer:2.self"),
                GroupMember("Alice", "did:peer:2.alice", picture = AvatarRef("chat-1", 2), chatId = "chat-1", nickname = "Mum"),
            ),
            ownPicture = AvatarRef(null, 7),
        )
        assertEquals("Mum", state.senderNameFor("did:peer:2.alice"))
        assertEquals(listOf("Current User" to AvatarRef(null, 7), "Mum" to AvatarRef("chat-1", 2)), state.members.map { it.name to it.picture })
    }

    @Test
    fun `our own row in the member list is coloured by the own seed, from the table and from the fallback`() {
        val fromTable = ChatUiState(conversation = group(), groupMembers = listOf(GroupMember("Current User", "did:peer:2.self", firstDid = "did:peer:2.first"))).members
        val fromParticipants = ChatUiState(conversation = group()).members

        assertEquals(AvatarGradient.OWN_SEED, fromTable.single().seed)
        assertEquals(AvatarGradient.OWN_SEED, fromParticipants.first { it.isSelf }.seed)
    }

    private fun direct(status: ConversationStatus = ConversationStatus.ACTIVE): Conversation = conversation(
        type = ConversationType.DIRECT,
        name = null,
        participants = listOf(self(), person("did:peer:2.alice", "Alice Johnson")),
        avatarUrl = null,
        status = status,
    )

    private fun group(status: ConversationStatus = ConversationStatus.ACTIVE): Conversation = conversation(
        type = ConversationType.GROUP,
        name = "Release crew",
        participants = listOf(self(), person("did:peer:2.mark", "Mark Anderson")),
        avatarUrl = null,
        status = status,
    )

    private fun whistle(
        name: String? = ORG_NAME,
        participants: List<Participant> = listOf(self(), organisation()),
        avatarUrl: String? = null,
        status: ConversationStatus = ConversationStatus.ACTIVE,
    ): Conversation = conversation(
        type = ConversationType.WHISTLE,
        name = name,
        participants = participants,
        avatarUrl = avatarUrl,
        status = status,
    )

    private fun conversation(
        type: ConversationType,
        name: String?,
        participants: List<Participant>,
        avatarUrl: String?,
        status: ConversationStatus = ConversationStatus.ACTIVE,
    ): Conversation = Conversation(
        id = "conversation_1",
        name = name,
        participants = participants,
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 0L,
        updatedAt = 0L,
        type = type,
        status = status,
        avatarUrl = avatarUrl,
        orgId = if (type == ConversationType.WHISTLE) ORG_ID else null,
    )

    private fun self(): Participant = Participant(
        userId = "did:peer:2.self",
        displayName = "Current User",
        avatarUrl = null,
        role = ParticipantRole.OWNER,
        joinedAt = 0L,
        isCurrentUser = true,
    )

    private fun organisation(userId: String = OPENER_DID): Participant = person(userId, ORG_NAME)

    private fun person(userId: String, displayName: String): Participant = Participant(
        userId = userId,
        displayName = displayName,
        avatarUrl = null,
        role = ParticipantRole.MEMBER,
        joinedAt = 0L,
        isCurrentUser = false,
    )

    private companion object {
        const val ORG_ID = "org_demo"
        const val ORG_NAME = "Nyx Demo Desk"
        const val OPENER_DID = "did:peer:2.opener"
        const val THREAD_DID = "did:peer:2.thread"
        const val LOGO_URL = "https://mediator.example/orgs/org_demo/logo.png"
    }

    @Test
    fun `a linked device, which never learns who takes a removal from us, warns of nobody`() {
        val handed = GroupAdmin(isUs = true, handedToUs = true, unable = listOf("did:key:zCarol"))

        assertTrue(ChatUiState(groupAdmin = handed).removalMissesSomeone)
        assertFalse(ChatUiState(groupAdmin = handed.copy(onMainDevice = false)).removalMissesSomeone)
    }
}
