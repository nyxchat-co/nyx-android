package com.nyx.nyxchat.ui.contactinfo

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The sheet has no Save button, so closing it is one of the ways a typed name is saved. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class ContactInfoSheetTest {

    @Test
    fun `should save the name when the sheet closes`() {
        var shown by mutableStateOf(true)
        var saves = 0
        ComposeSemanticsHost {
            MyApplicationTheme {
                if (shown) {
                    ContactInfoContent(
                        state = ContactInfoUiState(),
                        conversationId = "c",
                        onAdvancedToggled = {},
                        onDigitsMatch = {},
                        onClearVerification = {},
                        onNicknameDraftChange = {},
                        onNicknameSave = { saves++ },
                        onNicknameClear = {},
                        onChangePicture = {},
                        onRemovePicture = {},
                        onShowMyPictureChange = {},
                        onDismiss = {},
                    )
                }
            }
        }.use { host ->
            assertEquals(0, saves)

            shown = false
            host.settle()

            assertEquals(1, saves)
        }
    }
}
