package com.nyx.nyxchat.ui.chat

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.AttachmentSendAvailability
import com.nyx.nyxchat.domain.attachment.model.AttachmentSendFailure
import com.nyx.nyxchat.domain.attachment.model.PeerAttachmentSupport
import com.nyx.nyxchat.domain.chat.ScheduleRules
import com.nyx.nyxchat.domain.devices.ChatSetup
import com.nyx.nyxchat.domain.model.AvatarRef
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.GroupAdmin
import com.nyx.nyxchat.domain.model.GroupMember
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageRef
import com.nyx.nyxchat.domain.model.MessageText
import com.nyx.nyxchat.domain.model.PendingConnectionState
import com.nyx.nyxchat.domain.model.ReplyTo
import com.nyx.nyxchat.domain.whistle.model.WhistleNotice
import com.nyx.nyxchat.ui.common.OperationState
import com.nyx.nyxchat.ui.components.AvatarGradient
import kotlinx.coroutines.flow.map

/**
 * One row of the group member list.
 *
 * @property canRemove we created the group and may remove this member (`docs/protocols/groups.md`, "Leaving and removal"):
 *   never on our own row, and never in a group we did not create.
 */
@Immutable
data class GroupMemberUi(
    val groupDid: String,
    val name: String,
    val isSelf: Boolean,
    val canRemove: Boolean = false,
    val picture: AvatarRef? = null,
    /** What colours the member's avatar: see [GroupMember.avatarSeed]. */
    val seed: String = groupDid,
) {
    // Fixed text only: the DID and the name are what this app keeps out of logs
    override fun toString(): String = "GroupMemberUi(isSelf=$isSelf, canRemove=$canRemove)"
}

/** What the leave sheet asks of the group's admin ([ChatUiState.leaveAsAdmin]). */
@Immutable
sealed interface LeaveAsAdmin {
    /** A linked device: the group is left on the main device, so the sheet only says so. */
    data object OnMainDevice : LeaveAsAdmin

    /**
     * [candidates] can take over and [chosen], the group DID of one of them, is picked; none when nobody can. [someNotListed]:
     * there are members who cannot, on a version that takes no handover.
     */
    data class Choose(val candidates: List<GroupMemberUi>, val chosen: String?, val someNotListed: Boolean) : LeaveAsAdmin {
        // Fixed text only, as [GroupMemberUi]
        override fun toString(): String = "Choose(candidates=${candidates.size})"
    }
}

/**
 * What leaving the group, or deleting its chat, asks of [admin], null when that takes the admin away from nobody. [chosen] is
 * the member the person picked; the first who can take over is picked until they do.
 */
fun leaveAsAdminOf(admin: GroupAdmin, members: List<GroupMemberUi>, chosen: String?): LeaveAsAdmin? {
    if (!admin.leavesOthers) return null
    if (!admin.onMainDevice) return LeaveAsAdmin.OnMainDevice
    val candidates = admin.successors.mapNotNull { did -> members.firstOrNull { it.groupDid == did } }
    return LeaveAsAdmin.Choose(
        candidates = candidates,
        chosen = (candidates.firstOrNull { it.groupDid == chosen } ?: candidates.firstOrNull())?.groupDid,
        someNotListed = admin.unable.isNotEmpty(),
    )
}

/**
 * The message the composer is editing: its local id and its text as it stood when edit mode began,
 * which tells a changed draft from an unchanged one.
 */
data class EditingMessage(val messageId: String, val original: String) {
    // The words of a message
    override fun toString(): String = "EditingMessage(redacted)"
}

/**
 * UI state for individual chat screen
 */
data class ChatUiState(
    val conversation: Conversation? = null,
    /** The user's "Incognito keyboard" setting, read when the chat opened: the composer asks the keyboard not to learn or autocorrect. */
    val incognitoKeyboard: Boolean = false,
    /** Every chat goes through Tor, so a link opens in a browser that does not: a tap asks first. */
    val torForAll: Boolean = false,
    /**
     * The mediator refuses this build's forwards until the app is updated (`update_required`): the
     * composer is read-only, with a line that says why. What was written before stays queued and
     * goes out once the refusal lifts.
     */
    val updateRequired: Boolean = false,
    val messages: List<Message> = emptyList(),
    val isLoadingMessages: Boolean = false,
    /** The window holds the newest messages only; older ones are stored and load on demand. */
    val hasOlderMessages: Boolean = false,
    /** A page of older messages was asked for and has not landed. */
    val isLoadingOlder: Boolean = false,
    /** Originals quoted by messages in the window that exist but are older than the window, with their local ids: their quotes can be tapped. */
    val olderQuoted: Map<MessageRef, String> = emptyMap(),
    /** A jump to a quoted or searched message is waiting for the window to reach it. */
    val isJumping: Boolean = false,
    val isLoadingConversation: Boolean = false,
    val messageSendingState: OperationState<Message> = OperationState.Idle,
    val messageInput: String = "",
    // A string resource for the in-screen error; never a failure's text
    @StringRes val error: Int? = null,
    val scrollToMessageId: String? = null, // Message ID to scroll to (from search)
    /** The first message that was unread when the chat opened, which the list opens at and puts a divider above; null when none was. */
    val unreadAnchor: UnreadAnchor? = null,
    // Group chats only; empty for one-to-one conversations
    val groupMembers: List<GroupMember> = emptyList(),
    // Group chats only: every member the group has listed, those who left included, for naming senders
    val groupSenders: List<GroupMember> = emptyList(),
    /** Our own picture, for our row of the member list; null while we have none. */
    val ownPicture: AvatarRef? = null,
    val showMembersSheet: Boolean = false,
    // Overflow menu raised by the header's "more options" button, and its delete confirmation
    val showChatMenu: Boolean = false,
    val showDeleteConfirmation: Boolean = false,
    // A delete for everyone of a whistle whose organisation could not be asked: nothing was deleted
    val showDeleteUnreachable: Boolean = false,
    // Whistles only: the "close whistle" confirmation and the request it fires
    val showCloseWhistleConfirmation: Boolean = false,
    val isClosingWhistle: Boolean = false,
    // Groups only: the "leave group" confirmation and the leave it starts
    val showLeaveGroupConfirmation: Boolean = false,
    val isLeavingGroup: Boolean = false,
    // Groups only (`docs/protocols/groups.md`, "Leaving and removal"): who administers the group and whom the admin picked in
    // the leave sheet, whether the admin removed us, the member whose removal waits for its confirmation, and the removal it starts
    val groupAdmin: GroupAdmin = GroupAdmin(),
    val chosenSuccessorDid: String? = null,
    val wasRemovedFromGroup: Boolean = false,
    /** Why this linked device cannot write in the chat yet, or null ([com.nyx.nyxchat.domain.devices.ChatSetups]). */
    val chatSetup: ChatSetup? = null,
    /** Whether the chat of [chatSetup] can be asked for on this device ([com.nyx.nyxchat.domain.devices.ChatSetups.offersAsk]). */
    val chatSetupOffered: Boolean = false,
    /** The word on [chatSetup] is up: at the first opening of the chat, and whenever the person asks from its menu. */
    val showChatSetup: Boolean = false,
    val memberPendingRemoval: GroupMemberUi? = null,
    val isRemovingMember: Boolean = false,
    /**
     * Send was pressed on a whistle draft over [messageLimit]. The draft stays, and the composer
     * says why nothing left; the next edit clears it. A direct or group draft over the chat byte
     * budget is told through `ChatViewModel.transientMessages` instead, as those composers have no
     * footer.
     */
    val messageTooLong: Boolean = false,
    /** The attach sheet (camera, photos, files) is up. */
    val showAttachSheet: Boolean = false,
    /** The in-app camera covers the chat. */
    val showCamera: Boolean = false,
    /** The source URI of the pending photo the media editor is open on (`docs/protocols/attachments.md`); null while it is closed. */
    val editingPhoto: String? = null,
    /**
     * What the composer holds to send with the next message, in the order picked. A picked photo
     * carries its own "send as file" ([PendingAttachment.sendAsFile]).
     */
    val pendingAttachments: List<PendingAttachment> = emptyList(),
    /** Picks are being read for their kind; the sheet's decision is not in yet. */
    val isAddingAttachments: Boolean = false,
    /**
     * The voice note playing or paused in this chat, if any (`docs/protocols/attachments.md`, "On the device"): one at a
     * time, so a second tap elsewhere replaces it. Null while nothing is open, and again once the
     * app lock has released the player under the screen.
     */
    val voicePlayback: PlaybackUi? = null,
    /**
     * Why each attachment message of this process failed for good, by message id
     * (`docs/protocols/attachments.md`), for the line a failed bubble shows beside Retry. Empty after a
     * process restart: the transfer layer keeps the reasons in memory only.
     */
    val attachmentSendFailures: Map<String, AttachmentSendFailure> = emptyMap(),
    /**
     * A voice note is being recorded from the composer's mic (`docs/protocols/attachments.md`, "On the device"): how
     * long so far, which the pill shows in place of the field. Null while none is.
     */
    val voiceRecordingMs: Long? = null,
    /** Whether the recording is held under a finger, locked hands-free or paused; the pill and the mic follow it. */
    val voiceCapture: VoiceCapture = VoiceCapture.IDLE,
    /** The loudness of the last moments of the recording, 0 to [MAX_LEVEL], for the locked bar's waveform. */
    val voiceLevels: List<Int> = emptyList(),
    /**
     * The recorded voice note the composer holds to send, alone, with the draft as its caption
     *; null while it holds none. The draft and its key stay in the ViewModel.
     */
    val pendingVoiceNote: PendingVoiceNote? = null,
    /** The mic was only tapped: "Hold to record" shows under the composer for a moment. */
    val showVoiceHoldHint: Boolean = false,
    /**
     * Whistle threads only: what the thread's organisation takes from the source, its
     * `whistle_features` record (`docs/protocols/attachments.md`), as observed; null before it has been read
     * and in every other conversation. It decides [attachAvailability] and [voiceAvailability] there.
     */
    val whistleAttachmentSupport: PeerAttachmentSupport? = null,
    /**
     * Whistle threads only: the warnings Send is waiting on, the one on screen first. Empty
     * while none is up. Nothing has left while any remains: Cancel on any of them sends nothing and
     * keeps the selection.
     */
    val whistleConfirmations: List<WhistleConfirmation> = emptyList(),

    /**
     * Why a message of this whistle has not left, while it has not: Tor is not ready yet, or the
     * newsroom is busy and the open is tried again at a time. Null for any other conversation and
     * while the link works.
     */
    val whistleNotice: WhistleNotice? = null,
    /**
     * The message the next text will reply to, with the quote it will carry; null while none is
     * picked. Cleared by a text send and by an attachment or voice send, which carry no reply in
     * this phase.
     */
    val replyingTo: ReplyTo? = null,
    /**
     * The preview of the first https link in the draft, loading, ready or closed by the user; null
     * while there is none to show. Never set in a whistle thread, where no preview is built. It
     * leaves with the link, and with every send.
     */
    val linkPreviewDraft: LinkPreviewDraft? = null,
    /**
     * The message of ours the composer is editing, or null while it writes a new one. In edit
     * mode the field holds the text being changed, Send saves it, and the attach control, the mic,
     * a reply and the draft the composer held before wait for it to end.
     */
    val editing: EditingMessage? = null,
    /** The disappearing-messages choice (Off, 5 minutes, 1 hour, 1 day, 1 week) is up. */
    val showTimerSheet: Boolean = false,
    /** The choice of how long to mute is up. */
    val showMuteSheet: Boolean = false,
    /**
     * The composer's "View once" switch. While it is on the composer takes neither a caption nor
     * another item, and only the user turns it off: see [viewOnceHoldsSend].
     */
    val viewOnce: Boolean = false,
    /** In-conversation search is open: the header and composer give way to the search bar. */
    val isSearching: Boolean = false,
    /** What the search field holds, as typed. */
    val searchQuery: String = "",
    /**
     * The query [searchMatchIds] answers. It trails [searchQuery] by the debounce, and the bubbles
     * highlight this one so a mark never describes a different query than the count beside it.
     */
    val searchedQuery: String = "",
    /** Ids of the messages matching [searchedQuery], newest first. */
    val searchMatchIds: List<String> = emptyList(),
    /** Position of the current match in [searchMatchIds]; 0 is the newest. */
    val searchIndex: Int = 0,
) {
    /** The composer is in edit mode ([editing]). */
    val isEditing: Boolean
        get() = editing != null

    /** The match the list is parked on, or null when there is none. */
    val currentSearchMatchId: String?
        get() = searchMatchIds.getOrNull(searchIndex)

    /** Older matches lie further along [searchMatchIds]. */
    val canSearchOlder: Boolean
        get() = searchIndex < searchMatchIds.lastIndex

    val canSearchNewer: Boolean
        get() = searchIndex > 0

    /** The query was searched and nothing matched; false while the debounce is still running. */
    val searchHasNoResults: Boolean
        get() = searchedQuery.isNotBlank() && searchedQuery == searchQuery.trim() && searchMatchIds.isEmpty()

    /**
     * Check if we have enough data to display the chat
     */
    val isReady: Boolean
        get() = conversation != null && !isLoadingMessages && !isLoadingConversation

    /**
     * Messages sorted by timestamp (oldest first for chat display)
     */
    val sortedMessages: List<Message>
        get() = messages.sortedBy { it.timestamp }

    /**
     * Get the other participant for display in header
     */
    val otherParticipant: String?
        get() = conversation?.peerName

    val isGroup: Boolean
        get() = conversation?.type == ConversationType.GROUP

    val isWhistle: Boolean
        get() = conversation?.type == ConversationType.WHISTLE

    /** Whether the composer asks the keyboard not to learn: the user's setting at Standard, always at Medium and Maximum, where [torForAll] is on. */
    val incognitoComposer: Boolean
        get() = incognitoKeyboard || torForAll

    /**
     * The conversation is the note to self: no peer, nothing sent. The header names it in the
     * user's language ([headerTitle] has no name for it), and it has no info screen, timer or
     * verification to open.
     */
    val isNoteToSelf: Boolean
        get() = conversation?.isNoteToSelf == true

    /** We blocked this contact: the composer gives way to a bar with Unblock, and nothing can be sent. */
    val isBlocked: Boolean
        get() = conversation?.blocked == true

    /**
     * Received items may leave the app from this chat (`docs/protocols/attachments.md`, "On the device"): a direct or group
     * conversation, once its row has loaded; never a whistle thread, and nothing before the row
     * says which it is.
     */
    val canExportAttachments: Boolean
        get() = conversation != null && !isWhistle

    /**
     * The organisation has not accepted yet. The first message is queued until the accept names a
     * thread DID (the open carries no text), and the composer stays off until then; the repository
     * would queue anything else the same way (`docs/protocols/whistles.md`, "Handshake messages").
     */
    val isWhistlePending: Boolean
        get() = isWhistle && conversation?.status == ConversationStatus.PENDING

    /**
     * Where this device's invitation to the other person stands, or null once they accepted or
     * for any other conversation ([Conversation.pendingConnectionState]). The composer stays off
     * until the accept: nothing sent before it would be read.
     */
    val pendingConnection: PendingConnectionState?
        get() = conversation?.pendingConnectionState(System.currentTimeMillis())

    /** Either side closed the whistle. History stays readable; sending does not. */
    val isWhistleClosed: Boolean
        get() = isWhistle && conversation?.status == ConversationStatus.CLOSED

    /**
     * We left this group (`docs/protocols/groups.md`, "Leaving and removal"). History stays readable; sending does not, as
     * in a closed whistle.
     */
    val isGroupLeft: Boolean
        get() = isGroup && conversation?.status == ConversationStatus.CLOSED

    /**
     * The group is closed because its creator removed us (`docs/protocols/groups.md`, "Leaving and removal"), not because we
     * left: the same closed group as [isGroupLeft], told apart only in what it says.
     */
    val isGroupRemoved: Boolean
        get() = isGroupLeft && wasRemovedFromGroup

    /**
     * Whether a message that failed to send can be retried: not in a closed whistle or a group we
     * left, which take nothing new. Their failed messages stay FAILED, with no retry offered.
     */
    val canRetrySend: Boolean
        get() = !isWhistleClosed && !isGroupLeft && chatSetup == null

    /**
     * Whether the composer accepts anything.
     *
     * Gated on the whistle states, on a group we left and on a connection the other person has not
     * accepted: a DIRECT conversation is PENDING until the other person accepts the invite as
     * well, and the INVITE-ACCEPT is what binds the two sides' DIDs, so a message sent before it
     * would not be routed to a conversation on the other device. Also off while the mediator
     * refuses this build ([updateRequired]).
     */
    val canSendMessage: Boolean
        get() = !isWhistlePending && !isWhistleClosed && !isGroupLeft && !isBlocked && chatSetup == null && pendingConnection == null && !updateRequired

    /**
     * Whether the composer is on screen at all.
     *
     * False until the conversation row has loaded, and for a conversation that no longer exists:
     * until the row says what kind of conversation this is, a composer could be one that must
     * never show (a closed whistle's) or an enabled one over a thread that cannot take a message.
     *
     * False for a closed whistle and for a group we left. Nothing can be sent there again, so the
     * field and its character counter leave rather than sit inert under the thread; the banner
     * says why, and the message list takes their room back. A pending whistle keeps its composer, disabled through
     * [canSendMessage], because acceptance opens it. False too while a linked device cannot write in the chat yet ([chatSetup]); its
     * draft is kept meanwhile.
     *
     * The predicate tests the row rather than [isLoadingConversation] because the chat data
     * observation's `stateIn` initial value clears both loading flags before any row arrives.
     */
    val showsComposer: Boolean
        get() = conversation != null && !isWhistleClosed && !isGroupLeft && !isBlocked && chatSetup == null

    /**
     * Whether a swipe or an action may start a reply: the conversation takes a message and the
     * search bar does not cover the composer. A closed whistle and a group we left show no composer.
     */
    val canReply: Boolean
        get() = showsComposer && canSendMessage && !isSearching && !isEditing

    /**
     * The most text one message may carry here, in characters, or null where no character limit
     * applies.
     *
     * Whistle threads only: the organisation gateway ACKs and drops a basic message over 16 000
     * characters with no receipt, before it even looks the thread up (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet",
     * the same limit as `open` text in the protocol). Direct and group chats have no character limit and
     * no counter; their text is held only to [MessageText.MAX_CHAT_TEXT_BYTES], which
     * [ChatViewModel.sendMessage] checks when Send is pressed.
     */
    val messageLimit: Int?
        get() = if (isWhistle) MessageText.MAX_WHISTLE_TEXT_LENGTH else null

    /**
     * Length of the body the draft would leave as, in UTF-16 units.
     *
     * Trimmed as [ChatViewModel.sendMessage] trims it, then measured without U+0000, which the
     * repository removes when it packs the body ([MessageText.wireLength]). The stored row keeps
     * the text as typed; this counts what reaches the gateway. Zero when the draft holds only
     * U+0000 and whitespace, because such a draft is never sent.
     */
    val messageCharacterCount: Int
        get() {
            val content = messageInput.trim()
            return if (MessageText.hasText(content)) MessageText.wireLength(content) else 0
        }

    val isMessageOverLimit: Boolean
        get() = messageLimit?.let { limit -> messageCharacterCount > limit } ?: false

    /**
     * Whether the draft has anything to send and fits: what shows the Send button. With attachments
     * pending the text is their caption, which may be empty; a caption over its own limit
     * ([AppConstants.Validation.MAX_MESSAGE_LENGTH]) is refused when Send is pressed, with the draft kept.
     */
    val canSendDraft: Boolean
        get() = if (editing != null) {
            // Saving an edit needs a text that differs from the message's own
            messageCharacterCount > 0 && messageInput.trim() != editing.original.trim()
        } else {
            (messageCharacterCount > 0 || hasPendingAttachments || pendingVoiceNote != null) &&
                !isMessageOverLimit &&
                !isRecordingVoice &&
                !viewOnceHoldsSend
        }

    /**
     * Whether the draft may be scheduled, which a long press on Send offers: it can be sent, and
     * is a new text or attachments in a chat that takes a scheduled message ([ScheduleRules.takes]: not a
     * whistle thread, not the note to self). Not while a voice note is held or an edit is open.
     */
    val canScheduleDraft: Boolean
        get() = canSendDraft && canSendMessage && editing == null && pendingVoiceNote == null && ScheduleRules.takes(conversation)

    val hasPendingAttachments: Boolean
        get() = pendingAttachments.isNotEmpty()

    /**
     * Whether the composer offers its attach control. A whistle thread goes by its own record, and hides the control while that
     * record takes neither photos nor documents.
     */
    val attachAvailability: AttachmentSendAvailability
        get() = if (isEditing) {
            AttachmentSendAvailability.Hidden
        } else if (isWhistle) {
            AttachmentSendAvailability.ofWhistle(conversation, whistleAttachmentSupport)
        } else {
            AttachmentSendAvailability.of(conversation)
        }

    /** Whether a voice note is being recorded ([voiceRecordingMs]). */
    val isRecordingVoice: Boolean
        get() = voiceRecordingMs != null

    /**
     * Whether this conversation takes a voice note from the mic: as for the attach
     * control. In a whistle thread, while its record receives `voice`.
     */
    val voiceAvailability: AttachmentSendAvailability
        get() = if (isWhistle) {
            AttachmentSendAvailability.ofWhistle(conversation, whistleAttachmentSupport, AttachmentSendAvailability.VOICE_KINDS)
        } else {
            AttachmentSendAvailability.of(conversation)
        }

    /**
     * Whether the mic stands where Send does: the conversation takes a voice note, and the draft
     * has no text, nothing selected and no pick still being read, so Send replaces it as soon as
     * there is text or a pick. A recording under way keeps it.
     */
    val showsVoiceRecorder: Boolean
        get() = isRecordingVoice ||
            (
                !isEditing &&
                    canSendMessage &&
                    voiceAvailability is AttachmentSendAvailability.Available &&
                    messageCharacterCount == 0 &&
                    !hasPendingAttachments &&
                    !isAddingAttachments &&
                    pendingVoiceNote == null
                )

    /**
     * Whether the composer offers videos, from the Photo Picker and the camera's video mode, and
     * takes one: in every conversation but a whistle thread.
     */
    val offersVideo: Boolean
        get() = !isWhistle

    /**
     * Whether the attach sheet offers the camera and the Photo Picker: wherever the control opens,
     * except in a whistle thread whose record does not receive `image`.
     */
    val offersPhotos: Boolean
        get() = !isWhistle || AttachmentSendAvailability.offersInWhistle(AttachmentKind.IMAGE, conversation, whistleAttachmentSupport)

    /**
     * Whether the attach sheet offers the document picker: wherever the control opens, except in a
     * whistle thread whose record does not receive `file`.
     */
    val offersFiles: Boolean
        get() = !isWhistle || AttachmentSendAvailability.offersInWhistle(AttachmentKind.FILE, conversation, whistleAttachmentSupport)

    /**
     * Whether a picked photo's chip offers "Send as file". Never in a whistle thread, where
     * every photo is re-encoded and the original goes only as a document, with its warning. Nor
     * while "View once" is on, which a file cannot be.
     */
    val offersSendAsFile: Boolean
        get() = !isWhistle && !viewOnce

    /** The warning on screen of those Send is waiting on in a whistle thread, if any. */
    val whistleConfirmation: WhistleConfirmation?
        get() = whistleConfirmations.firstOrNull()

    /**
     * Whether the held voice note's chip says "Your voice can identify you": in a whistle
     * thread, with every voice note, for as long as the composer holds it before it is sent.
     */
    val showsVoiceWarning: Boolean
        get() = isWhistle && pendingVoiceNote != null

    /**
     * Whether anything that tells the other side may be offered. Not in a chat this linked device cannot write in yet ([chatSetup]): a
     * reaction, a pin, a delete for everyone, a leave or a call would look done there and reach nobody. What only reads, and a delete
     * here, stay.
     */
    val takesActions: Boolean
        get() = chatSetup == null

    /** Whether the chat's menu offers to use it on this device: not while an ask is on its way. */
    val canAskForChat: Boolean
        get() = chatSetupOffered && chatSetup != null && chatSetup != ChatSetup.SETTING_UP && !isBlocked

    /** Whether a sheet or a question of the chat is up. */
    val hasSheetUp: Boolean
        get() = showChatMenu ||
            showDeleteConfirmation ||
            showDeleteUnreachable ||
            showCloseWhistleConfirmation ||
            showLeaveGroupConfirmation ||
            showMembersSheet ||
            showAttachSheet ||
            showTimerSheet ||
            showMuteSheet ||
            memberPendingRemoval != null ||
            whistleConfirmations.isNotEmpty()

    /** The conversation as the rules of those actions read it: none where they are not offered. */
    val actingConversation: Conversation?
        get() = conversation.takeIf { takesActions }

    /**
     * The disappearing-messages timer is offered in a live direct chat or group; never in a
     * whistle thread or the note to self, and not once a group is left or the chat closed.
     */
    val canSetTimer: Boolean
        get() = actingConversation?.let { (it.type == ConversationType.DIRECT || it.type == ConversationType.GROUP) && it.status == ConversationStatus.ACTIVE } == true

    /** The chat's timer in seconds, 0 for off. */
    val timerSecs: Int
        get() = conversation?.disappearSecs ?: 0

    /**
     * "View once" is offered for exactly one photo or video sent as such, with no text and no voice
     * note, in a direct chat or group.
     */
    val viewOnceOffered: Boolean
        get() {
            val held = pendingAttachments.singleOrNull() ?: return false
            return (held.kind == AttachmentKind.IMAGE || held.kind == AttachmentKind.VIDEO) &&
                !held.sendAsFile &&
                pendingVoiceNote == null &&
                !MessageText.hasText(messageInput) &&
                (conversation?.type == ConversationType.DIRECT || conversation?.type == ConversationType.GROUP)
        }

    /** Whether the "View once" row shows: while it is offered, and while it is on, so it is never on unseen. */
    val showsViewOnce: Boolean
        get() = viewOnceOffered || viewOnce

    /**
     * "View once" is on for a selection that cannot go view-once, as when a share or a slow pick
     * lands after it was turned on. Send waits until the user turns it off or removes what is in
     * the way, so the photo never leaves as one that stays.
     */
    val viewOnceHoldsSend: Boolean
        get() = viewOnce && !viewOnceOffered

    /** Closing is offered on a live whistle only — a closed one has nothing left to close. */
    val canCloseWhistle: Boolean
        get() = isWhistle && !isWhistleClosed && !isClosingWhistle

    /** Whether we are the group's admin: the removal of a member and the group's name and picture are the admin's. */
    val isGroupCreator: Boolean
        get() = groupAdmin.isUs

    /** What leaving asks of the admin, null when leaving takes the admin away from nobody. */
    val leaveAsAdmin: LeaveAsAdmin?
        get() = leaveAsAdminOf(groupAdmin, members, chosenSuccessorDid)

    /** A removal by an admin who was handed the group does not reach a member on an old version, other than the one removed. */
    val removalMissesSomeone: Boolean
        get() = groupAdmin.handedToUs && groupAdmin.onMainDevice && groupAdmin.unable.any { it != memberPendingRemoval?.groupDid }

    /** Leaving is offered on an ACTIVE group only — a group we left has nothing left to leave. */
    val canLeaveGroup: Boolean
        get() = isGroup && actingConversation?.status == ConversationStatus.ACTIVE && !isLeavingGroup

    /**
     * Removing a member is offered to the group's creator only, in an ACTIVE group, and not while a
     * leave or another removal is under way (`docs/protocols/groups.md`, "Leaving and removal").
     */
    val canRemoveMembers: Boolean
        get() = isGroup &&
            actingConversation?.status == ConversationStatus.ACTIVE &&
            isGroupCreator &&
            !isLeavingGroup &&
            !isRemovingMember

    /** Renaming is offered to the group's creator only, in an ACTIVE group (`group-info`). */
    val canRenameGroup: Boolean
        get() = isGroup && actingConversation?.status == ConversationStatus.ACTIVE && isGroupCreator && !isLeavingGroup

    /**
     * Our own DID inside this conversation. For a group that is our per-group DID, which is what
     * `Message.senderId` carries for messages we sent.
     */
    val currentUserDid: String?
        get() = conversation?.participants?.firstOrNull { it.isCurrentUser }?.userId

    /**
     * Members of the group, ourselves included.
     *
     * The member table is the fresher source; the conversation participant list is the fallback
     * for a group whose member broadcast has not arrived yet. Only a row of the member table can
     * be removed: the repository removes current members only.
     */
    val members: List<GroupMemberUi>
        get() = when {
            !isGroup -> emptyList()
            groupMembers.isNotEmpty() -> groupMembers.map { member ->
                val isSelf = member.groupDid == currentUserDid
                GroupMemberUi(
                    groupDid = member.groupDid,
                    name = member.shownName,
                    isSelf = isSelf,
                    canRemove = canRemoveMembers && !isSelf,
                    picture = if (isSelf) ownPicture else member.picture,
                    seed = if (isSelf) AvatarGradient.OWN_SEED else member.avatarSeed,
                )
            }
            else -> conversation?.participants.orEmpty().map { participant ->
                GroupMemberUi(
                    groupDid = participant.userId,
                    name = conversation?.nicknameOf(participant.userId) ?: participant.displayName,
                    isSelf = participant.isCurrentUser,
                    picture = ownPicture.takeIf { participant.isCurrentUser },
                    seed = if (participant.isCurrentUser) AvatarGradient.OWN_SEED else participant.userId,
                )
            }
        }

    val memberCount: Int
        get() = members.size

    /** The members the `@` list offers: the member table without us, nobody who has no name to write. */
    val mentionCandidates: List<GroupMember>
        get() = if (!isGroup || !canSendMessage) emptyList() else groupMembers.filter { it.groupDid != currentUserDid && it.name.isNotBlank() }

    /**
     * The group DIDs a mention in this chat may name: the member table, the senders of the loaded
     * messages (who include members that left), the participant list and ourselves.
     */
    val knownMemberDids: Set<String>
        get() = if (!isGroup) {
            emptySet()
        } else {
            buildSet {
                groupMembers.mapTo(this) { it.groupDid }
                groupSenders.mapTo(this) { it.groupDid }
                conversation?.participants?.mapTo(this) { it.userId }
                currentUserDid?.let(::add)
            }
        }

    /**
     * Name shown in the header: the group name for groups, the organisation for whistles, the
     * other person otherwise. Null while nothing names the conversation, so the screen shows its
     * localized fallback.
     */
    val headerTitle: String?
        get() = when (conversation?.type) {
            ConversationType.GROUP -> conversation?.displayName
            ConversationType.WHISTLE -> whistleOrganizationName
            else -> otherParticipant
        }

    /**
     * The organisation behind a whistle, as its row names it.
     *
     * Read from the row directly rather than through `Conversation.displayName`, whose last resort
     * is an untranslated "Unknown". The row name comes first because it is the directory's own
     * name for the organisation; the organisation participant carries the same name and stays
     * named after accept rebinds it to the thread DID.
     */
    private val whistleOrganizationName: String?
        get() = conversation?.name?.takeIf { it.isNotBlank() }
            ?: conversation?.participants
                ?.firstOrNull { !it.isCurrentUser }
                ?.displayName
                ?.takeIf { it.isNotBlank() }

    /** Logo of the organisation behind a whistle; null for every other conversation type. */
    val headerLogoUrl: String?
        get() = if (isWhistle) conversation?.avatarUrl else null

    val isMuted: Boolean
        get() = conversation?.isMuted == true

    /**
     * Resolves a message sender to a display name.
     *
     * A nickname the user gave the sender comes first. Then it falls back through the member table
     * (members who left included, so their old messages keep the name), then the conversation
     * participants, then a short tail of the sender DID — enough to tell two unnamed senders apart
     * without inventing a name. Returns null when there is nothing at all to show.
     */
    fun senderNameFor(senderId: String): String? {
        if (senderId.isBlank()) return null
        conversation?.nicknameOf(senderId)?.let { return it }
        val member = groupMembers.firstOrNull { it.groupDid == senderId }
            ?: groupSenders.firstOrNull { it.groupDid == senderId }
        if (member != null) {
            return member.name.ifBlank { null } ?: senderId.didTail()
        }
        conversation?.participants?.firstOrNull { it.userId == senderId }?.let { participant ->
            return participant.displayName.ifBlank { null } ?: senderId.didTail()
        }
        return senderId.didTail()
    }
}

/** Last few characters of a DID, as a last-resort label for an unnamed sender. */
private fun String.didTail(): String = "\u2026" + takeLast(DID_TAIL_LENGTH)

private const val DID_TAIL_LENGTH = 6
