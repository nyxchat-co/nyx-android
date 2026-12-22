package com.nyx.nyxchat.domain.version.repository

import com.nyx.nyxchat.domain.version.model.UpdateChannel

/** The channel this install came from, read from the system's record of its installer. */
fun interface UpdateChannelProvider {
    fun channel(): UpdateChannel
}
