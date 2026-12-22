package com.nyx.nyxchat.domain.repository

/** The disappearing-messages lifetime every new direct chat and group of this phone starts with, kept on the device. */
interface DefaultChatTimerRepository {
    /** The lifetime in seconds; 0 (off) when none was chosen or the stored value is not one of the timer's choices. */
    fun secs(): Int

    fun setSecs(secs: Int)
}
