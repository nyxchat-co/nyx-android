package com.nyx.nyxchat.ui.security

import androidx.compose.ui.window.Dialog
import androidx.core.view.WindowCompat
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.model.ThemeMode
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/**
 * A dialog has a window of its own, and a full-screen one such as the PIN prompt decides what the
 * system bar icons look like while it is open: they must read on the palette it is drawn in.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class SecureDialogWindowAppearanceTest {

    private fun iconsAreDark(mode: ThemeMode): Pair<Boolean, Boolean> {
        var result: Pair<Boolean, Boolean>? = null
        ComposeSemanticsHost {
            MyApplicationTheme(themeMode = mode) {
                Dialog(onDismissRequest = {}) { SecureDialogWindow() }
            }
        }.use {
            val window = checkNotNull(ShadowDialog.getLatestDialog()).window!!
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            result = controller.isAppearanceLightStatusBars to controller.isAppearanceLightNavigationBars
        }
        return result!!
    }

    @Test
    fun `a dialog in the light palette has dark system bar icons`() {
        val (status, navigation) = iconsAreDark(ThemeMode.LIGHT)

        assertTrue("status bar", status)
        assertTrue("navigation bar", navigation)
    }

    @Test
    fun `a dialog in the dark palette has white system bar icons`() {
        val (status, navigation) = iconsAreDark(ThemeMode.DARK)

        assertFalse("status bar", status)
        assertFalse("navigation bar", navigation)
    }
}
