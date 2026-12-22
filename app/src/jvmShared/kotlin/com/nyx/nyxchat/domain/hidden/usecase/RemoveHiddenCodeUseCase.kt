package com.nyx.nyxchat.domain.hidden.usecase

import com.nyx.nyxchat.domain.hidden.repository.HiddenCodeRepository
import javax.inject.Inject

/** Removes the secret code and unhides every hidden conversation. The caller asks the PIN first. */
class RemoveHiddenCodeUseCase @Inject constructor(
    private val hiddenCodes: HiddenCodeRepository,
) {
    suspend operator fun invoke() = hiddenCodes.removeCode()
}
