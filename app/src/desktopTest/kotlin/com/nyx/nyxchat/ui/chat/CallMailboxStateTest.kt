package com.nyx.nyxchat.ui.chat

import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.runComposeUiTest
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class CallMailboxStateTest {
    @Test
    fun `whether calls ride a mailbox is asked again once the chat takes actions`() = runComposeUiTest {
        var takesActions by mutableStateOf(false)
        // A linked device has a mailbox for the chat only once it is set up, under the DID the chat named all along
        var setUp = false

        setContent {
            val mailbox by rememberCallMailbox("did:peer:root", takesActions) { setUp }
            Text(if (mailbox) "mailbox" else "none")
        }
        onNodeWithText("none").assertExists()

        setUp = true
        takesActions = true
        waitForIdle()

        onNodeWithText("mailbox").assertExists()
    }
}
