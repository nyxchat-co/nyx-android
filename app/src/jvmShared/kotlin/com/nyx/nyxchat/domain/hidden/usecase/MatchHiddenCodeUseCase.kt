package com.nyx.nyxchat.domain.hidden.usecase

import com.nyx.nyxchat.domain.hidden.repository.HiddenCodeRepository
import javax.inject.Inject

/**
 * Whether a chat-list search query is the secret code, or the code typed into the sheet a hide or a
 * hidden note to self opens. Called for every non-blank query, whatever its shape, so a right code
 * and a wrong one cost the same.
 */
class MatchHiddenCodeUseCase @Inject constructor(
    private val hiddenCodes: HiddenCodeRepository,
) {
    suspend operator fun invoke(candidate: String): Boolean = hiddenCodes.matches(candidate)
}
