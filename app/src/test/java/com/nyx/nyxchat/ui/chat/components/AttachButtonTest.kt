package com.nyx.nyxchat.ui.chat.components

import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.isDisabled
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The composer's attach control (`docs/protocols/attachments.md`, "On the device"): enabled it opens
 * the sheet; disabled it is announced disabled and opens nothing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class AttachButtonTest {

    @Test
    fun `should open the sheet when enabled`() {
        var opened = 0
        ComposeSemanticsHost {
            MyApplicationTheme {
                AttachButton(enabled = true, onClick = { opened++ })
            }
        }.use { host ->
            val control = host.nodeWithContentDescription("Attach a photo or file")

            assertFalse(control.isDisabled)
            host.click(control)
            assertEquals(1, opened)
        }
    }

    @Test
    fun `should be announced disabled when disabled`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                AttachButton(enabled = false, onClick = {})
            }
        }.use { host ->
            val control = host.nodeWithContentDescription("Attach a photo or file")

            assertTrue(control.isDisabled)
        }
    }
}
