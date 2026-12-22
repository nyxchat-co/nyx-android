package com.nyx.nyxchat.domain.notification.usecase

import com.nyx.nyxchat.domain.NoParamsSyncUseCase
import com.nyx.nyxchat.domain.notification.WakeHintsKeeper
import javax.inject.Inject

/** Started by the signed-in shell, past the PIN, so the push path learns which chats are muted and the one chat there is. */
class KeepWakeHintsFreshUseCase
@Inject
constructor(
    private val keeper: WakeHintsKeeper,
) : NoParamsSyncUseCase<Unit> {
    override operator fun invoke() = keeper.keepFresh()
}
