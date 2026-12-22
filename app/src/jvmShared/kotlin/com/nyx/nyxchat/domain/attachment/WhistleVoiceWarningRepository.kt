package com.nyx.nyxchat.domain.attachment

/**
 * Whether the user has been told, once, that a voice note can identify them in a whistle thread.
 * One flag for the whole app, read when the mic is pressed and written when the warning shows.
 */
interface WhistleVoiceWarningRepository {
    /** True once the warning has been shown; false until then. */
    fun isSeen(): Boolean

    fun markSeen()
}
