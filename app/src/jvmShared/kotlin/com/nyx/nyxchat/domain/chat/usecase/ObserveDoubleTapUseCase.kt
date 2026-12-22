package com.nyx.nyxchat.domain.chat.usecase

import com.nyx.nyxchat.domain.NoParamsSyncUseCase
import com.nyx.nyxchat.domain.model.DoubleTapChoice
import com.nyx.nyxchat.domain.repository.DoubleTapRepository
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

/** What a double tap on a bubble does on this phone. The flow always holds a value: the stored choice, or the default. */
class ObserveDoubleTapUseCase @Inject constructor(
    private val doubleTapRepository: DoubleTapRepository,
) : NoParamsSyncUseCase<StateFlow<DoubleTapChoice>> {

    override operator fun invoke(): StateFlow<DoubleTapChoice> = doubleTapRepository.choice
}
