package com.nyx.nyxchat.ui.contactinfo

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The sheet has no Save button, so closing it and leaving the app are among the ways a typed name is saved. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class ContactInfoSheetTest {

    @Test
    fun `should save the name when the sheet closes`() {
        var shown by mutableStateOf(true)
        var saves = 0
        ComposeSemanticsHost { if (shown) Sheet { saves++ } }.use { host ->
            assertEquals(0, saves)

            shown = false
            host.settle()

            assertEquals(1, saves)
        }
    }

    @Test
    fun `should save the name when the app leaves the screen, since a lock or a killed process closes nothing`() {
        var saves = 0
        val owner = object : LifecycleOwner {
            override val lifecycle: LifecycleRegistry = LifecycleRegistry.createUnsafe(this)
        }
        owner.lifecycle.currentState = Lifecycle.State.RESUMED
        ComposeSemanticsHost { CompositionLocalProvider(LocalLifecycleOwner provides owner) { Sheet { saves++ } } }.use {
            owner.lifecycle.handleLifecycleEvent(Lifecycle.Event.ON_STOP)

            assertEquals(1, saves)
        }
    }

    @Composable
    private fun Sheet(onNicknameSave: () -> Unit) {
        MyApplicationTheme {
            ContactInfoContent(
                state = ContactInfoUiState(),
                conversationId = "c",
                onAdvancedToggled = {},
                onDigitsMatch = {},
                onClearVerification = {},
                onNicknameDraftChange = {},
                onNicknameSave = onNicknameSave,
                onNicknameClear = {},
                onChangePicture = {},
                onRemovePicture = {},
                onShowMyPictureChange = {},
                onDismiss = {},
            )
        }
    }
}
