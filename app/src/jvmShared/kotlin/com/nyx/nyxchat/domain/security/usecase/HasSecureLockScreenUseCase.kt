package com.nyx.nyxchat.domain.security.usecase

import com.nyx.nyxchat.domain.NoParamsSyncUseCase
import com.nyx.nyxchat.domain.security.DeviceLockState
import javax.inject.Inject

/** Whether the phone has a secure lock screen; onboarding and Settings warn when it has none. */
class HasSecureLockScreenUseCase @Inject constructor(
    private val deviceLockState: DeviceLockState,
) : NoParamsSyncUseCase<Boolean> {
    override fun invoke(): Boolean = deviceLockState.hasSecureLockScreen()
}
