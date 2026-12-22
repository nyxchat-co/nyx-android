package com.nyx.nyxchat.domain.security.usecase

import com.nyx.nyxchat.domain.SyncUseCase
import com.nyx.nyxchat.domain.repository.ScreenSecurityRepository
import javax.inject.Inject

/** Turns screen security on or off; the windows collecting the flow apply it at once. */
class SetScreenSecurityUseCase @Inject constructor(
    private val repository: ScreenSecurityRepository,
) : SyncUseCase<Boolean, Unit> {
    override operator fun invoke(params: Boolean) = repository.setEnabled(params)
}
