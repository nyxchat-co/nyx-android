package com.nyx.nyxchat.domain.chat.usecase

import com.nyx.nyxchat.domain.SyncUseCase
import com.nyx.nyxchat.domain.model.DoubleTapChoice
import com.nyx.nyxchat.domain.repository.DoubleTapRepository
import javax.inject.Inject

/** Stores what a double tap on a bubble does; the chat collecting the flow applies it at once. */
class SetDoubleTapUseCase @Inject constructor(
    private val doubleTapRepository: DoubleTapRepository,
) : SyncUseCase<DoubleTapChoice, Unit> {

    override operator fun invoke(params: DoubleTapChoice) = doubleTapRepository.setChoice(params)
}
