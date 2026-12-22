package com.nyx.nyxchat.domain.attachment.model

import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType

/**
 * Whether the composer of a conversation offers its attach control and its mic.
 *
 * In a direct chat, a group and the note to self the controls depend on the conversation alone,
 * never on what the peer's app has announced: [of]. A whistle thread goes by its organisation's
 * `whistle_features` record instead ([ofWhistle]), which is a setting of the organisation.
 */
sealed interface AttachmentSendAvailability {

    /**
     * No control at all: a conversation that is closed, one whose row has not loaded, or a
     * whistle thread whose organisation takes none of the control's kinds ([ofWhistle]).
     */
    data object Hidden : AttachmentSendAvailability

    /** The attach sheet opens. */
    data object Available : AttachmentSendAvailability

    companion object {
        /** The kinds this build's composer sends; a peer that receives none of them cannot take what it picks. */
        val SENT_KINDS: Set<AttachmentKind> = setOf(AttachmentKind.IMAGE, AttachmentKind.VIDEO, AttachmentKind.FILE)

        /** What the composer's hold-to-record mic sends; it is offered by [of] with these kinds. */
        val VOICE_KINDS: Set<AttachmentKind> = setOf(AttachmentKind.VOICE)

        /** What a whistle source sends: photos, voice notes and documents. Never video. */
        val WHISTLE_KINDS: Set<AttachmentKind> = setOf(AttachmentKind.IMAGE, AttachmentKind.VOICE, AttachmentKind.FILE)

        /**
         * The availability for [conversation]: [Hidden] for a whistle thread (it goes by its own
         * record, [ofWhistle]), a closed conversation and no conversation, [Available] otherwise.
         */
        fun of(conversation: Conversation?): AttachmentSendAvailability = if (conversation == null || conversation.type == ConversationType.WHISTLE || conversation.status == ConversationStatus.CLOSED) Hidden else Available

        /**
         * The availability in a whistle thread, from [support], the thread's
         * `whistle_features` record (null before it has been read), for a control that sends
         * [kinds]: [Available] once the thread is active and its organisation lists
         * `attachments/1` and receives one of [kinds] that a source sends ([WHISTLE_KINDS]);
         * [Hidden] otherwise. A thread whose record is unknown or lists no `attachments/1` shows no
         * control at all, rather than a disabled one with a hint: there is nobody to wait for and
         * nothing to update, only an organisation that has not turned attachments on.
         */
        fun ofWhistle(conversation: Conversation?, support: PeerAttachmentSupport?, kinds: Set<AttachmentKind> = SENT_KINDS): AttachmentSendAvailability {
            if (conversation?.type != ConversationType.WHISTLE || conversation.status != ConversationStatus.ACTIVE) return Hidden
            val receives = support is PeerAttachmentSupport.Supported && support.receive.any { it in kinds && it in WHISTLE_KINDS }
            return if (receives) Available else Hidden
        }

        /**
         * Whether a whistle thread's composer offers, and takes, an item of [kind]: a kind a source
         * sends ([WHISTLE_KINDS]) that the thread's record [support] receives, in an active thread.
         * Never a video.
         */
        fun offersInWhistle(kind: AttachmentKind, conversation: Conversation?, support: PeerAttachmentSupport?): Boolean = kind in WHISTLE_KINDS && ofWhistle(conversation, support, setOf(kind)) == Available
    }
}
