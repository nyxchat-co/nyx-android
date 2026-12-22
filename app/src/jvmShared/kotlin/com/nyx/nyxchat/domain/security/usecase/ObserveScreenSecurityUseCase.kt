package com.nyx.nyxchat.domain.security.usecase

import com.nyx.nyxchat.domain.NoParamsSyncUseCase
import com.nyx.nyxchat.domain.repository.ScreenSecurityRepository
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

/**
 * Whether screenshots, recordings and the recents thumbnail are blocked. The flow always holds a
 * value, the stored choice from the moment the preferences open, so a window can take it before
 * its first frame.
 */
class ObserveScreenSecurityUseCase @Inject constructor(
    private val repository: ScreenSecurityRepository,
) : NoParamsSyncUseCase<StateFlow<Boolean>> {
    override operator fun invoke(): StateFlow<Boolean> = repository.enabled
}
