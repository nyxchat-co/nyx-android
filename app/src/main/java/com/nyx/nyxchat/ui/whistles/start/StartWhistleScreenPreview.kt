package com.nyx.nyxchat.ui.whistles.start

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import com.nyx.nyxchat.ui.whistles.WhistleError

private val previewState = StartWhistleUiState(
    isLoadingOrganization = false,
    organizationName = "Demo News",
    organizationDid = "did:peer:opener",
    organizationActive = true,
)

@Composable
private fun PreviewStartWhistle(state: StartWhistleUiState) {
    MyApplicationTheme {
        StartWhistleContent(
            state = state,
            onBackClick = {},
            onMessageChange = {},
            onSendClick = {},
            onRetryLoadClick = {},
        )
    }
}

@Preview(name = "Light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Preview(name = "Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "RTL", locale = "ar", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Large text", fontScale = 1.5f, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun StartWhistleContentPreview() {
    PreviewStartWhistle(previewState)
}

/** With a draft in the field, so the counter and the live Send button are both visible. */
@Preview(name = "Draft", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun StartWhistleDraftPreview() {
    PreviewStartWhistle(
        previewState.copy(
            message = "The tender for the northern depot was awarded three weeks before the " +
                "call for bids closed.",
        ),
    )
}

@Preview(name = "Empty message", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun StartWhistleValidationPreview() {
    PreviewStartWhistle(previewState.copy(validation = StartWhistleValidation.EMPTY))
}

@Preview(name = "Send failed", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun StartWhistleSendErrorPreview() {
    PreviewStartWhistle(
        previewState.copy(
            message = "Something happened.",
            sendError = WhistleError.NETWORK,
        ),
    )
}

/** The organisation stopped accepting between the directory and this screen. */
@Preview(name = "Not accepting", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun StartWhistleInactivePreview() {
    PreviewStartWhistle(previewState.copy(organizationActive = false))
}

@Preview(name = "Sending", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun StartWhistleSendingPreview() {
    PreviewStartWhistle(previewState.copy(message = "Something happened.", isSending = true))
}

@Preview(name = "Load failed", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun StartWhistleLoadErrorPreview() {
    PreviewStartWhistle(
        StartWhistleUiState(
            isLoadingOrganization = false,
            loadError = WhistleError.DIRECTORY_UNAVAILABLE,
        ),
    )
}
