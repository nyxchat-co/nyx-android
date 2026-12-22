package com.nyx.nyxchat.ui.whistles.start

import androidx.compose.runtime.Immutable
import com.nyx.nyxchat.domain.model.MessageText
import com.nyx.nyxchat.domain.whistle.usecase.OpenWhistleUseCase
import com.nyx.nyxchat.ui.whistles.WhistleError

/** A local check the form can make before anything leaves the device. */
enum class StartWhistleValidation {
    /** Nothing was written. */
    EMPTY,

    /** Longer than `docs/protocols/whistles.md`, "Handshake messages" allows. */
    TOO_LONG,
}

/**
 * State of the start-a-whistle form.
 *
 * The organisation is read out of the verified directory already on the device, so the form can
 * name who the message goes to and refuse to send to one that has stopped accepting. Nothing
 * about the *user* is loaded: this screen must never call `GetUserProfileUseCase` or anything
 * else that could put a display name into scope (`docs/protocols/whistles.md`, "Handshake messages").
 */
@Immutable
data class StartWhistleUiState(
    val isLoadingOrganization: Boolean = true,
    val organizationName: String = "",
    /**
     * Opener DID of the entry the user actually saw.
     *
     * Carried into `OpenWhistleUseCase` as `expectedDid` so the repository can refuse to open
     * when its own re-fetch returns a different DID (`docs/protocols/whistles.md`, "Signed directory"). Without it,
     * a directory swapped between browsing and sending would silently redirect the whistle.
     */
    val organizationDid: String = "",
    val organizationActive: Boolean = false,
    val loadError: WhistleError? = null,
    val message: String = "",
    val isSending: Boolean = false,
    val sendError: WhistleError? = null,
    val validation: StartWhistleValidation? = null,
    /** The mediator refuses this build's messages, so the report cannot be sent. */
    val updateRequired: Boolean = false,
) {
    /**
     * Length of what would actually be sent.
     *
     * U+0000 removed, then trimmed ([MessageText.sendable]), because that is how
     * [OpenWhistleUseCase] measures — a counter reading 16 000 over a message the use case
     * accepts, or the reverse, is worse than no counter at all. A draft of only U+0000 and
     * whitespace counts 0 and so cannot be sent.
     */
    val characterCount: Int
        get() = MessageText.sendable(message).length

    val maxCharacters: Int
        get() = OpenWhistleUseCase.MAX_FIRST_MESSAGE_LENGTH

    val isOverLimit: Boolean
        get() = characterCount > maxCharacters

    val showForm: Boolean
        get() = !isLoadingOrganization && loadError == null

    val showLoadError: Boolean
        get() = !isLoadingOrganization && loadError != null

    val canSend: Boolean
        get() = showForm &&
            organizationActive &&
            organizationDid.isNotBlank() &&
            !isSending &&
            characterCount > 0 &&
            !isOverLimit &&
            !updateRequired
}
