package com.nyx.nyxchat.domain.model

/**
 * The Coil model of a profile picture: the chat that holds it, or null for our own, and the
 * revision it was set at. The data layer's fetcher reads the bytes when a request runs and hands
 * them to the isolated decoder, so a model the UI holds opens nothing by itself. The revision is in
 * the memory cache key, so a changed picture is loaded again without any invalidation.
 */
data class AvatarRef(val conversationId: String?, val rev: Long) {
    override fun toString() = "AvatarRef(rev=$rev)"
}
