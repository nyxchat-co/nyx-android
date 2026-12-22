package com.nyx.nyxchat.domain.chat.usecase

import com.nyx.nyxchat.domain.NoParamsSyncUseCase
import com.nyx.nyxchat.domain.model.MessageTextSize
import com.nyx.nyxchat.domain.repository.MessageTextSizeRepository
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

/** How large message text is drawn on this phone. The flow always holds a value: the stored size, or the default. */
class ObserveMessageTextSizeUseCase @Inject constructor(
    private val messageTextSizeRepository: MessageTextSizeRepository,
) : NoParamsSyncUseCase<StateFlow<MessageTextSize>> {

    override operator fun invoke(): StateFlow<MessageTextSize> = messageTextSizeRepository.size
}
