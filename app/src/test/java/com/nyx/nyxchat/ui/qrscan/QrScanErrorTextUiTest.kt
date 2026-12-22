package com.nyx.nyxchat.ui.qrscan

import androidx.test.core.app.ApplicationProvider
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The scanner's error line says something for every [QrScanError]: before this, only three of the
 * nineteen values reached the screen, and a failure after a scan was invisible.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class QrScanErrorTextUiTest {

    private fun text(error: QrScanError): String = ApplicationProvider.getApplicationContext<android.content.Context>().getString(error.messageRes())

    @Test
    fun `should show the text of every scan error`() {
        QrScanError.entries.forEach { error ->
            ComposeSemanticsHost { MyApplicationTheme { QrScanErrorText(error = error) } }.use { host ->
                assertTrue("$error shows no text", host.hasText(text(error)))
            }
        }
    }

    @Test
    fun `should show nothing when there is no error`() {
        ComposeSemanticsHost { MyApplicationTheme { QrScanErrorText(error = null) } }.use { host ->
            QrScanError.entries.forEach { error -> assertFalse(host.hasText(text(error))) }
        }
    }
}
