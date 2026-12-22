package com.nyx.nyxchat.domain.whistle.usecase

import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.MessageText
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.whistle.repository.WhistleRepository
import javax.inject.Inject

/**
 * Opens a whistle to an organisation with the source's first message.
 *
 * [expectedDid] is the opener DID of the directory entry the user actually saw (from the
 * verified, cached list); the repository re-fetches the entry and refuses to open when the DID
 * differs (`docs/protocols/whistles.md`, "Signed directory").
 *
 * [firstMessage] is measured and handed over as [MessageText.sendable] makes it: U+0000 removed,
 * then trimmed. A draft of only U+0000 and whitespace is refused as empty here, before the
 * repository, and the limit counts only what actually leaves (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet").
 *
 * The call can suspend for several seconds
 * ([com.nyx.nyxchat.constants.AppConstants.WebSocket.SEND_WAIT_FOR_AUTH_MS]) before any work
 * starts: the repository
 * waits, bounded, for a socket that is re-authenticating after a drop, and answers with
 * [AppError.NetworkError] when it does not come back in time. Callers keep their sending state up
 * for the whole call.
 *
 * @return the id of the new `WHISTLE` conversation to navigate to
 */
class OpenWhistleUseCase @Inject constructor(
    private val whistleRepository: WhistleRepository,
) {
    suspend operator fun invoke(
        orgId: String,
        expectedDid: String,
        firstMessage: String,
    ): Result<String> {
        val text = MessageText.sendable(firstMessage)
        if (orgId.isBlank()) {
            return Result.Error(AppError.ValidationError("Organisation id is required"))
        }
        if (expectedDid.isBlank()) {
            return Result.Error(AppError.ValidationError("Organisation DID is required"))
        }
        if (text.isEmpty()) {
            return Result.Error(AppError.ValidationError("First message is required"))
        }
        if (text.length > MAX_FIRST_MESSAGE_LENGTH) {
            return Result.Error(AppError.ValidationError("First message is too long"))
        }
        return whistleRepository.openWhistle(orgId, expectedDid, text)
    }

    companion object {
        /** `docs/protocols/whistles.md`, "Handshake messages": `text` ≤ 16 000 characters, the limit thread messages share. */
        const val MAX_FIRST_MESSAGE_LENGTH = MessageText.MAX_WHISTLE_TEXT_LENGTH
    }
}
