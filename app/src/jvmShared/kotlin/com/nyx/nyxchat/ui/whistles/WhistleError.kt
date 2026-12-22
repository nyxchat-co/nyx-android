package com.nyx.nyxchat.ui.whistles

import androidx.annotation.StringRes
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.model.AppError

/**
 * What went wrong, in the vocabulary the Whistles screens speak.
 *
 * ViewModels hold this rather than a resolved `String`, so no `Context` reaches a ViewModel and
 * the message re-resolves after a locale change.
 */
enum class WhistleError {
    /** The mediator could not be reached, or answered with something unusable. Retryable. */
    DIRECTORY_UNAVAILABLE,

    /**
     * A directory document arrived but did not verify. `docs/protocols/whistles.md`, "Signed directory" discards such
     * a document whole, so this is a hard stop rather than something to retry.
     */
    SIGNATURE_INVALID,

    /**
     * The directory verified but its signed `expires_at` has passed. New whistles are paused until
     * a newer document arrives, so a retry can succeed.
     */
    DIRECTORY_EXPIRED,

    /**
     * The entry changed its opener DID since the user read it. The screen refreshes the entry and
     * asks the user to check it and send again.
     */
    ENTRY_CHANGED,

    /** The organisation verified fine but is not accepting whistles. */
    ORG_INACTIVE,

    /**
     * The directory verified, and this organisation is not in it.
     *
     * Distinct from [DIRECTORY_UNAVAILABLE] on purpose: nothing is wrong with the network or the
     * document, the entry has been withdrawn. Telling a source "we could not reach the directory"
     * invites them to sit and retry over a connection that is working perfectly.
     */
    ORG_NOT_LISTED,

    /** No connectivity. */
    NETWORK,

    /** Anything else. */
    GENERIC,
    ;

    /**
     * Retrying is only worth offering when the failure could plausibly go away on its own.
     *
     * [ORG_NOT_LISTED] counts: a forced revalidation can pick up a newer document that carries
     * the entry again.
     */
    val isRetryable: Boolean
        get() = this == DIRECTORY_UNAVAILABLE ||
            this == DIRECTORY_EXPIRED ||
            this == NETWORK ||
            this == GENERIC ||
            this == ORG_NOT_LISTED
}

/**
 * Maps a domain error onto the whistle vocabulary.
 *
 * The whistle-specific [AppError] cases carry the distinction the UI needs; everything else
 * collapses to network or generic, because there is nothing more specific a source could act on.
 */
fun AppError.toWhistleError(): WhistleError = when (this) {
    is AppError.DirectoryUnavailable -> WhistleError.DIRECTORY_UNAVAILABLE
    is AppError.DirectorySignatureInvalid -> WhistleError.SIGNATURE_INVALID
    is AppError.DirectoryExpired -> WhistleError.DIRECTORY_EXPIRED
    is AppError.DirectoryEntryChanged -> WhistleError.ENTRY_CHANGED
    is AppError.OrganizationInactive -> WhistleError.ORG_INACTIVE
    is AppError.NetworkError -> WhistleError.NETWORK
    else -> WhistleError.GENERIC
}

/** Message for a failure while loading or refreshing the directory. */
@StringRes
fun WhistleError.directoryMessageRes(): Int = when (this) {
    WhistleError.DIRECTORY_UNAVAILABLE -> R.string.whistles_error_directory_unavailable
    WhistleError.SIGNATURE_INVALID -> R.string.whistles_error_signature_invalid
    WhistleError.DIRECTORY_EXPIRED -> R.string.whistles_error_directory_expired
    WhistleError.ENTRY_CHANGED -> R.string.whistles_error_entry_changed
    WhistleError.ORG_INACTIVE -> R.string.whistles_error_org_inactive
    WhistleError.ORG_NOT_LISTED -> R.string.whistles_error_org_not_listed
    WhistleError.NETWORK -> R.string.whistles_error_network
    WhistleError.GENERIC -> R.string.whistles_error_generic
}

/** Message for a failure while opening a whistle. */
@StringRes
fun WhistleError.openMessageRes(): Int = when (this) {
    WhistleError.DIRECTORY_UNAVAILABLE -> R.string.whistles_error_directory_unavailable
    WhistleError.SIGNATURE_INVALID -> R.string.whistles_error_signature_invalid
    WhistleError.DIRECTORY_EXPIRED -> R.string.whistles_error_directory_expired
    WhistleError.ENTRY_CHANGED -> R.string.whistles_error_entry_changed
    WhistleError.ORG_INACTIVE -> R.string.whistles_error_org_inactive
    WhistleError.ORG_NOT_LISTED -> R.string.whistles_error_org_not_listed
    WhistleError.NETWORK -> R.string.whistles_error_network
    WhistleError.GENERIC -> R.string.whistles_error_open_failed
}

/** Message for a failure while loading a single organisation. */
@StringRes
fun WhistleError.organizationMessageRes(): Int = when (this) {
    WhistleError.DIRECTORY_UNAVAILABLE -> R.string.whistles_error_directory_unavailable
    WhistleError.SIGNATURE_INVALID -> R.string.whistles_error_signature_invalid
    WhistleError.DIRECTORY_EXPIRED -> R.string.whistles_error_directory_expired
    WhistleError.ENTRY_CHANGED -> R.string.whistles_error_entry_changed
    WhistleError.ORG_INACTIVE -> R.string.whistles_error_org_inactive
    WhistleError.ORG_NOT_LISTED -> R.string.whistles_error_org_not_listed
    WhistleError.NETWORK -> R.string.whistles_error_network
    WhistleError.GENERIC -> R.string.error_state_body_device
}
