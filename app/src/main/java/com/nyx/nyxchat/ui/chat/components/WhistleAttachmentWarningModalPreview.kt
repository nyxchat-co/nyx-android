package com.nyx.nyxchat.ui.chat.components

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.nyx.nyxchat.domain.attachment.model.WhistleAttachmentWarning
import com.nyx.nyxchat.ui.theme.MyApplicationTheme

@Preview(name = "Light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Preview(name = "Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "RTL", locale = "ar", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Large text", fontScale = 1.5f, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun WhistlePhotoWarningPreview() {
    MyApplicationTheme {
        WhistleAttachmentWarningContent(
            warning = WhistleAttachmentWarning.PHOTO,
            onConfirm = {},
            onDismiss = {},
        )
    }
}

@Preview(name = "Document, light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Preview(name = "Document, dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Document, RTL", locale = "ar", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Document, large text", fontScale = 1.5f, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun WhistleDocumentWarningPreview() {
    MyApplicationTheme {
        WhistleAttachmentWarningContent(
            warning = WhistleAttachmentWarning.DOCUMENT,
            onConfirm = {},
            onDismiss = {},
            documentName = "Q3 board minutes (final, annotated).docx",
            keepOriginalName = false,
        )
    }
}

@Preview(name = "Document, name kept", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun WhistleDocumentKeepNamePreview() {
    MyApplicationTheme {
        WhistleAttachmentWarningContent(
            warning = WhistleAttachmentWarning.DOCUMENT,
            onConfirm = {},
            onDismiss = {},
            documentName = "contract.pdf",
            keepOriginalName = true,
        )
    }
}
