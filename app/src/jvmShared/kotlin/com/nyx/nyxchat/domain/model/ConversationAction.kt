package com.nyx.nyxchat.domain.model

/**
 * What the chat list and the Whistles list can do to the conversations a long press selects. The
 * same list serves the selection bar and the sheet of a single row, so one set of rules says what
 * each offers ([ConversationActions]).
 */
enum class ConversationAction(
    /** Asks one confirmation before it runs, for the whole selection. */
    val isDestructive: Boolean = false,
) {
    PIN,
    UNPIN,
    MUTE,
    UNMUTE,
    ARCHIVE,
    UNARCHIVE,
    MARK_READ,
    MARK_UNREAD,
    HIDE,
    UNHIDE,

    /** Ends a whistle from the source's side; the thread stays readable. */
    CLOSE_WHISTLE(isDestructive = true),
    DELETE(isDestructive = true),
}

/** The rules for which [ConversationAction]s a selection offers. */
object ConversationActions {

    /**
     * The actions offered for [selection], in the order they are shown. An action is offered only
     * when every selected row supports it:
     * - the note to self takes only hide (reveal, in the hidden list) and delete: nothing arrives
     *   in it, it is local, and it is always pinned first;
     * - a chat or group takes pin (unpin when all are pinned), mute (unmute when all are muted, so
     *   a mixed selection mutes), archive (unarchive when all are archived), mark read (when any has unread messages, else mark unread), hide and delete;
     * - a whistle takes close (when any is still open), mute, archive, mark read (only while some row is
     *   unread), hide and delete, and no pin and no mark unread;
     * - [inHiddenList] swaps hide for reveal and offers no archive: a chat that is both lives only in the hidden list.
     */
    fun available(selection: List<Conversation>, inHiddenList: Boolean = false): List<ConversationAction> {
        if (selection.isEmpty()) return emptyList()
        val hide = if (inHiddenList) ConversationAction.UNHIDE else ConversationAction.HIDE
        if (selection.any { it.isNoteToSelf }) return listOf(hide, ConversationAction.DELETE)

        val noWhistle = selection.none { it.type == ConversationType.WHISTLE }
        val allWhistles = selection.all { it.type == ConversationType.WHISTLE }
        return buildList {
            if (noWhistle) add(if (selection.all { it.isPinned }) ConversationAction.UNPIN else ConversationAction.PIN)
            add(if (selection.all { it.isMuted }) ConversationAction.UNMUTE else ConversationAction.MUTE)
            if (!inHiddenList) add(if (selection.all { it.isArchived }) ConversationAction.UNARCHIVE else ConversationAction.ARCHIVE)
            if (selection.any { it.hasUnreadMessages }) {
                add(ConversationAction.MARK_READ)
            } else if (noWhistle) {
                add(ConversationAction.MARK_UNREAD)
            }
            if (allWhistles && selection.any { it.status != ConversationStatus.CLOSED }) add(ConversationAction.CLOSE_WHISTLE)
            add(hide)
            add(ConversationAction.DELETE)
        }
    }
}
