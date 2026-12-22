package com.nyx.nyxchat.ui.whistles.directory

import androidx.compose.runtime.Immutable
import com.nyx.nyxchat.domain.whistle.model.Organization
import com.nyx.nyxchat.ui.whistles.WhistleError
import java.time.LocalDate

/**
 * Everything the organisation detail screen draws.
 *
 * A UI mirror of [Organization] for the same stability reason as [OrgListItemUi], and because the
 * detail screen flattens the nested `OrganizationVerification` into the two fields it renders.
 */
@Immutable
data class OrgDetailUi(
    val id: String,
    val name: String,
    val description: String,
    val logoUrl: String?,
    val verified: Boolean,
    /**
     * How the directory verified the organisation, mapped onto a label the screen can explain.
     * Null for an unverified organisation or one whose entry names no method.
     */
    val verificationMethod: OrgVerificationMethod?,
    /**
     * Calendar day of the verification, in the offset the directory published. Null for an
     * unverified organisation or a date the directory published in an unreadable form.
     */
    val verifiedOn: LocalDate?,
    val kind: String,
    val topics: List<String>,
    val languages: List<String>,
    val countries: List<String>,
    val responseTimeHint: String?,
    val active: Boolean,
    /** https-only; see [toDetailUi]. Null when the entry published nothing usable. */
    val policyUrl: String?,
    /** https-only; see [toDetailUi]. */
    val website: String?,
    val retentionDays: Int?,
)

/**
 * Maps a verified directory entry onto the detail model.
 *
 * Links are dropped unless they are https. The directory schema admits plain http, and a row the
 * screen draws but the ViewModel then refuses to open is a dead control — the user taps it,
 * nothing happens, and there is nothing to explain that. Dropping it here means the only links
 * rendered are links that will open.
 */
fun Organization.toDetailUi(): OrgDetailUi {
    // Verification details accompany a verified entry only, so the method line always agrees
    // with the badge. The directory records a method independently of `verified`.
    val shownVerification = verification?.takeIf { verified }

    return OrgDetailUi(
        id = id,
        name = name,
        description = description,
        logoUrl = logoUrl,
        verified = verified,
        verificationMethod = verificationMethodOf(shownVerification?.method),
        verifiedOn = parseVerificationDate(shownVerification?.verifiedAt),
        kind = kind,
        topics = topics,
        languages = languages,
        countries = countries,
        responseTimeHint = responseTimeHint,
        active = active,
        policyUrl = policyUrl?.takeIf { it.startsWith(HTTPS_PREFIX) },
        website = website?.takeIf { it.startsWith(HTTPS_PREFIX) },
        retentionDays = retentionDays,
    )
}

/** Links leave the app; they go over TLS or they are not offered. */
private const val HTTPS_PREFIX = "https://"

/**
 * State of the organisation detail screen.
 *
 * Four render paths: loading, the organisation, the load failure, and — inside the success
 * path — the disabled call to action for an organisation that is not accepting whistles. There is
 * no empty state: the screen is always addressed by a concrete organisation id, so "nothing to
 * show" is a failure rather than an emptiness.
 */
@Immutable
data class OrgDetailUiState(
    val isLoading: Boolean = true,
    val organization: OrgDetailUi? = null,
    val error: WhistleError? = null,
    /**
     * A policy or website link the user tapped and has not yet confirmed.
     *
     * Held rather than opened, because following it leaves the app and gives the organisation's
     * own server the source's IP address. Non-null means the confirmation is on screen.
     */
    val pendingLinkUrl: String? = null,
) {
    val showContent: Boolean
        get() = !isLoading && organization != null

    val showError: Boolean
        get() = !isLoading && organization == null && error != null

    /** The call to action is live only for an organisation that is currently taking whistles. */
    val canStartWhistle: Boolean
        get() = organization?.active == true
}
