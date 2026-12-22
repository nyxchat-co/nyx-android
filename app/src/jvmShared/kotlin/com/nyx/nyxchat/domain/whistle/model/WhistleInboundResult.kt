package com.nyx.nyxchat.domain.whistle.model

/**
 * What an organisation's accept or close did to the whistle it names (`docs/protocols/whistles.md`, "Handshake messages",
 * the whistles protocol), as `WhistleRepository.handleWhistleAccept` and `handleWhistleClose` report it.
 */
sealed interface WhistleInboundResult {
    /**
     * The accept bound the thread and activated the whistle, or the close ended the thread.
     *
     * [isMuted] is the whistle conversation's mute flag: a muted whistle notifies nobody, the same
     * as a muted chat and as its advertise without the `message` wake (`docs/protocols/push.md`, "Advertise attributes and hints").
     * [isHidden] is its hidden flag: a hidden whistle notifies as a chat, never as a whistle.
     */
    data class Applied(val isMuted: Boolean, val isHidden: Boolean) : WhistleInboundResult

    /** Dropped, refused or unreadable, or a redelivery: the whistle is as it was. */
    data object Unchanged : WhistleInboundResult
}
