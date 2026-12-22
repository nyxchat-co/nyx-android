package com.nyx.nyxchat.ui.media

import androidx.compose.runtime.Immutable
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.attachment.model.ConversationMediaItem
import com.nyx.nyxchat.domain.attachment.model.LinkMessage
import com.nyx.nyxchat.domain.control.VerifyLinkCodec
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.ui.chat.AttachmentUi
import com.nyx.nyxchat.ui.chat.LinkDetector
import com.nyx.nyxchat.ui.chat.isOwnMessage
import com.nyx.nyxchat.ui.chat.toAttachmentUi

/**
 * The three tabs of a conversation's media screen.
 *
 * @property labelRes the tab's name.
 * @property emptyRes what the tab says while it has nothing to list.
 */
enum class MediaTab(val labelRes: Int, val emptyRes: Int) {
    /** Pictures and videos, a grid of thumbnails. */
    MEDIA(R.string.media_tab_media, R.string.media_empty_media),

    /** The web links found in the text of the conversation's messages. */
    LINKS(R.string.media_tab_links, R.string.media_empty_links),

    /** Every other attachment but a voice note: a card with its name, size and date. */
    FILES(R.string.media_tab_files, R.string.media_empty_files),
}

/**
 * One tab's rows, newest first, as far as its window reaches.
 *
 * @property isLoading the first page has not been read yet.
 * @property hasMore the conversation holds older rows than the last one here.
 * @property rowsRead how many rows the window returned. It is [items]'s size for pictures, videos and
 *   files; the Links tab reads links out of messages, so a larger window that found no new link
 *   differs from the one before by this alone, and a list that watches for the end of its rows
 *   keys on it to ask again.
 */
@Immutable
data class TabContent<T>(
    val items: List<T> = emptyList(),
    val isLoading: Boolean = true,
    val hasMore: Boolean = false,
    val rowsRead: Int = items.size,
)

/**
 * A picture, a video or a file as the media screen draws it: the item as a bubble would draw it,
 * which also says what a tap on it does, and the time of its message.
 */
@Immutable
data class MediaEntry(
    val item: AttachmentUi,
    val timestamp: Long,
) {
    // Fixed text only: the item's name is what this app keeps out of logs
    override fun toString(): String = "MediaEntry(kind=${item.kind}, state=${item.state})"
}

/**
 * A link found in a message's text, as a row of the Links tab.
 *
 * @property id unique in the tab: the message and the link's place in it.
 * @property messageId the message that holds the link, which is also where its thumbnail is asked for.
 * @property url what opening it opens (`https://` put in front of a bare domain, a scheme in capitals
 *   made lower case).
 * @property shown the link exactly as the text has it.
 * @property host the site, read from [url] as written and never sent by a peer.
 * @property title the stored preview's title; null when the message has no preview of this link, and
 *   in a whistle thread.
 * @property description the stored preview's description.
 * @property hasThumb the message has a stored thumbnail of this link's preview.
 * @property timestamp when the message was sent or received.
 */
@Immutable
data class LinkEntry(
    val id: String,
    val messageId: String,
    val url: String,
    val shown: String,
    val host: String,
    val title: String?,
    val description: String?,
    val hasThumb: Boolean,
    val timestamp: Long,
) {
    // Fixed text only: the address and the page's words are what this app keeps out of logs
    override fun toString(): String = "LinkEntry(hasPreview=${title != null}, hasThumb=$hasThumb)"
}

/**
 * What the media screen shows.
 *
 * @property conversation the conversation the screen is about, null until it has loaded.
 * @property isGone the conversation was deleted while the screen was open; the screen leaves.
 */
@Immutable
data class ConversationMediaUiState(
    val tab: MediaTab = MediaTab.MEDIA,
    val conversation: Conversation? = null,
    val isGone: Boolean = false,
    val media: TabContent<MediaEntry> = TabContent(),
    val links: TabContent<LinkEntry> = TabContent(),
    val files: TabContent<MediaEntry> = TabContent(),
    val torForAll: Boolean = false,
) {
    /**
     * A link asks before it opens in a whistle thread, where it can come from anyone who got hold
     * of the thread; until the conversation is known, since it may be one; and while Tor is on for
     * all chats, since the browser does not go through it.
     */
    val confirmsLinks: Boolean
        get() = conversation == null || conversation.type == ConversationType.WHISTLE || torForAll
}

/**
 * [item] as the media screen draws it, in [conversation]: the same mapping the chat's bubble and
 * the viewer use, so the item offers what it offers there. An export is offered in a direct or
 * group conversation that has loaded and never in a whistle thread (`docs/protocols/attachments.md`, "On the device"); a
 * view-once item is not listed, so none reaches here.
 */
internal fun ConversationMediaItem.toEntry(conversation: Conversation?): MediaEntry {
    val ownDid = conversation?.participants?.firstOrNull { it.isCurrentUser }?.userId
    val isWhistle = conversation?.type == ConversationType.WHISTLE
    return MediaEntry(
        item = attachment.toAttachmentUi(
            messageId = messageId,
            isOwn = isOwnMessage(senderId, ownDid),
            messageStatus = messageStatus,
            canExport = conversation != null && !isWhistle,
            isWhistle = isWhistle,
        ),
        timestamp = timestamp,
    )
}

/** The most links one message adds to the list: a message can hold thousands, and the rest is in the chat. */
internal const val MAX_LINKS_PER_MESSAGE = 20

/**
 * The links in [message]'s text, in order, each once, with the preview the message was stored with
 * when it is the preview of that link. The text is only read: nothing is fetched or opened, and a
 * preview is whatever the sender's phone put in the message. In a whistle thread a stored preview is
 * never read (the chat shows the domain alone there), so the row carries the host and nothing more.
 */
internal fun linkEntriesOf(message: LinkMessage, isWhistle: Boolean): List<LinkEntry> {
    val preview = message.preview.takeUnless { isWhistle }
    return LinkDetector.links(message.content)
        .distinctBy { it.url }
        .take(MAX_LINKS_PER_MESSAGE)
        .mapIndexed { index, link ->
            val previewOfLink = preview?.takeIf { it.url == link.shown }
            LinkEntry(
                id = "${message.messageId}:$index",
                messageId = message.messageId,
                url = link.url,
                shown = link.shown,
                host = LinkDetector.hostOf(link.url),
                title = previewOfLink?.title,
                description = previewOfLink?.description,
                hasThumb = previewOfLink?.hasThumb == true,
                timestamp = message.timestamp,
            )
        }
}

/** What a tap on a link does. */
enum class LinkTap {
    /** It asks first, with the whole address. */
    CONFIRM,

    /** It opens in whatever app takes it. */
    OPEN,

    /** It is Nyx's own verification link, which verifies only from the channel outside Nyx it was sent over. */
    VERIFY_OUTSIDE,
}

/**
 * What a tap on [url] does: a verification link is refused whatever its spelling, then the link
 * asks first where [confirmsLinks] (a whistle thread), and otherwise opens. Decided on the address
 * the opener is given, here for the one place every link of this screen goes through.
 */
internal fun linkTapOf(url: String, confirmsLinks: Boolean): LinkTap = when {
    VerifyLinkCodec.pointsAtVerification(url) -> LinkTap.VERIFY_OUTSIDE
    confirmsLinks -> LinkTap.CONFIRM
    else -> LinkTap.OPEN
}
