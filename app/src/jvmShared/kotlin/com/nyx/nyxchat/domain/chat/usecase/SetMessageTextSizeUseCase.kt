package com.nyx.nyxchat.domain.chat.usecase

import com.nyx.nyxchat.domain.SyncUseCase
import com.nyx.nyxchat.domain.model.MessageTextSize
import com.nyx.nyxchat.domain.repository.MessageTextSizeRepository
import javax.inject.Inject

/** Stores how large message text is drawn; the chat collecting the flow applies it at once. */
class SetMessageTextSizeUseCase @Inject constructor(
    private val messageTextSizeRepository: MessageTextSizeRepository,
) : SyncUseCase<MessageTextSize, Unit> {

    override operator fun invoke(params: MessageTextSize) = messageTextSizeRepository.setSize(params)
}
