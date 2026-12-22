package com.nyx.nyxchat.ui.whistles.directory

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import com.nyx.nyxchat.ui.whistles.WhistleError
import java.time.LocalDate

internal val previewOrganization = OrgDetailUi(
    id = "org_demo_news",
    name = "Demo News",
    description = "An investigative desk covering public procurement and municipal contracts. " +
        "Whistles are read by two journalists and nobody else; nothing is published without " +
        "checking back with the source first.",
    logoUrl = null,
    verified = true,
    verificationMethod = OrgVerificationMethod.MANUAL,
    verifiedOn = LocalDate.of(2026, 7, 14),
    kind = "media",
    topics = listOf("corruption", "public_procurement"),
    languages = listOf("en", "sr"),
    countries = listOf("RS", "BA"),
    responseTimeHint = "Usually replies within 2 working days",
    active = true,
    policyUrl = "https://example.org/policy",
    website = "https://example.org",
    retentionDays = 90,
)

@Composable
private fun PreviewDetail(state: OrgDetailUiState) {
    MyApplicationTheme {
        OrgDetailContent(
            state = state,
            onBackClick = {},
            onRetryClick = {},
            onStartWhistleClick = {},
            onLinkClick = {},
            onLinkDismiss = {},
            onLinkConfirmed = {},
        )
    }
}

@Preview(name = "Light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Preview(name = "Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "RTL", locale = "ar", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Large text", fontScale = 1.5f, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun OrgDetailContentPreview() {
    PreviewDetail(OrgDetailUiState(isLoading = false, organization = previewOrganization))
}

/** Unverified, with none of the optional fields filled in. */
@Preview(name = "Sparse entry", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun OrgDetailSparsePreview() {
    PreviewDetail(
        OrgDetailUiState(
            isLoading = false,
            organization = previewOrganization.copy(
                name = "Građanska mreža",
                verified = false,
                verificationMethod = null,
                verifiedOn = null,
                responseTimeHint = null,
                policyUrl = null,
                website = null,
                retentionDays = null,
            ),
        ),
    )
}

/** The call to action is disabled, and the reason sits above it rather than in a toast. */
@Preview(name = "Not accepting", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Not accepting, large text", fontScale = 1.5f, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun OrgDetailInactivePreview() {
    PreviewDetail(
        OrgDetailUiState(
            isLoading = false,
            organization = previewOrganization.copy(active = false),
        ),
    )
}

@Preview(name = "Load failed", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun OrgDetailErrorPreview() {
    PreviewDetail(OrgDetailUiState(isLoading = false, error = WhistleError.DIRECTORY_UNAVAILABLE))
}

/** The warning shown before a policy or website link hands over the source's IP address. */
@Preview(name = "Leaving for a link", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Leaving for a link, RTL", locale = "ar", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Leaving for a link, large text", fontScale = 1.5f, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun OrgDetailExternalLinkPreview() {
    PreviewDetail(
        OrgDetailUiState(
            isLoading = false,
            organization = previewOrganization,
            pendingLinkUrl = "https://example.org/policy",
        ),
    )
}
