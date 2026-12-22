package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.domain.model.MessageTextSize
import com.nyx.nyxchat.domain.repository.MessageTextSizeRepository
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** The message text size kept in [UserPreferences], one flow for the chat and for Settings. */
@Singleton
class MessageTextSizeRepositoryImpl @Inject constructor(
    private val userPreferences: UserPreferences,
) : MessageTextSizeRepository {
    override val size: StateFlow<MessageTextSize> get() = userPreferences.messageTextSize

    override fun setSize(size: MessageTextSize) = userPreferences.saveMessageTextSize(size)
}
