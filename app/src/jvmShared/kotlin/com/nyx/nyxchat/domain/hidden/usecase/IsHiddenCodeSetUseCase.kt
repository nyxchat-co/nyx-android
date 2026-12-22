package com.nyx.nyxchat.domain.hidden.usecase

import com.nyx.nyxchat.domain.hidden.repository.HiddenCodeRepository
import javax.inject.Inject

/** Whether a secret code is set. Asked when a hide or a hidden note to self is opened. */
class IsHiddenCodeSetUseCase @Inject constructor(
    private val hiddenCodes: HiddenCodeRepository,
) {
    suspend operator fun invoke(): Boolean = hiddenCodes.isSet()
}
