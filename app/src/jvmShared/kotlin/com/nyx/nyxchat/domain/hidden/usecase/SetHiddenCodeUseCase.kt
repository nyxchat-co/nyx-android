package com.nyx.nyxchat.domain.hidden.usecase

import com.nyx.nyxchat.domain.hidden.repository.HiddenCodeRepository
import javax.inject.Inject

/**
 * Sets the secret code, replacing the one before, and hides the conversations in `hide` with it in one transaction.
 * The caller asks the PIN first: the PIN is the authority to set or replace the code.
 */
class SetHiddenCodeUseCase @Inject constructor(
    private val hiddenCodes: HiddenCodeRepository,
) {
    /** @throws IllegalArgumentException when [code] is not a valid secret code */
    suspend operator fun invoke(code: String, hide: List<String> = emptyList()) = hiddenCodes.setCode(code, hide)
}
