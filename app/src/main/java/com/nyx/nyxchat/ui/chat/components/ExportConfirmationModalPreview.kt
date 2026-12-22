package com.nyx.nyxchat.ui.chat.components

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.nyx.nyxchat.domain.attachment.model.ExportAction
import com.nyx.nyxchat.domain.attachment.model.ExportWarning
import com.nyx.nyxchat.ui.theme.MyApplicationTheme

@Preview(name = "Light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Preview(name = "Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "RTL", locale = "ar", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Large text", fontScale = 1.5f, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun ExportConfirmationOfficePreview() {
    MyApplicationTheme {
        ExportConfirmationContent(
            action = ExportAction.OPEN_WITH,
            warning = ExportWarning.OFFICE_DOCUMENT,
            onConfirm = {},
            onDismiss = {},
        )
    }
}

@Preview(name = "Share a file, light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Preview(name = "Share a file, dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun ExportConfirmationFilePreview() {
    MyApplicationTheme {
        ExportConfirmationContent(
            action = ExportAction.SHARE,
            warning = ExportWarning.OTHER_APP,
            onConfirm = {},
            onDismiss = {},
        )
    }
}

@Preview(name = "Preparing, light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Preview(name = "Preparing, dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Preparing, large text", showBackground = true, fontScale = 1.5f, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun ExportPreparingIndicatorPreview() {
    MyApplicationTheme {
        ExportPreparingIndicator()
    }
}
