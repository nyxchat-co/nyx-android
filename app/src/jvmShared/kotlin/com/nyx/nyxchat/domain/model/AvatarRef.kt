package com.nyx.nyxchat.domain.model

/**
 * The Coil model of a profile picture: the chat that holds it, or null for our own, and the
 * revision it was set at. [local] is the picture the user gave the contact of that chat, kept apart
 * from the one the contact set. The data layer's fetcher reads the bytes when a request runs and
 * hands them to the isolated decoder, so a model the UI holds opens nothing by itself. All three are
 * in the memory cache key, so a changed picture is loaded again without any invalidation.
 */
data class AvatarRef(val conversationId: String?, val rev: Long, val local: Boolean = false) {
    override fun toString() = "AvatarRef(rev=$rev)"

    companion object {
        /**
         * The picture of the contact of a direct chat, the one place that decides it: the user's own for them when [localRev] is
         * set, else the one they set when the chat holds it ([hasAvatar]), else none. Not for a group or a whistle.
         */
        fun ofContact(conversationId: String, localRev: Long?, hasAvatar: Boolean, avatarRev: Long): AvatarRef? = when {
            localRev != null -> AvatarRef(conversationId, localRev, local = true)
            hasAvatar -> AvatarRef(conversationId, avatarRev)
            else -> null
        }
    }
}
