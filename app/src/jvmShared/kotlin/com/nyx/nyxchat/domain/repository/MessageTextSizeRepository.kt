package com.nyx.nyxchat.domain.repository

import com.nyx.nyxchat.domain.model.MessageTextSize
import kotlinx.coroutines.flow.StateFlow

/** The message text size of this phone: kept locally, never sent anywhere and not part of a backup. */
interface MessageTextSizeRepository {
    /** The current size; [MessageTextSize.DEFAULT] until the user makes a choice. */
    val size: StateFlow<MessageTextSize>

    fun setSize(size: MessageTextSize)
}
