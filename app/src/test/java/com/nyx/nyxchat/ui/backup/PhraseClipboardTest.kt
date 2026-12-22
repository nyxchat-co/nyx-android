package com.nyx.nyxchat.ui.backup

import android.content.ClipboardManager
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.components.SensitiveClip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class PhraseClipboardTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val clipboard = context.getSystemService(ClipboardManager::class.java)
    private val words = listOf("legal", "winner", "thank")

    private fun passTime(millis: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))

    @Test
    fun `the phrase is copied as a sensitive clip and cleared after a minute`() {
        PhraseClipboard.copy(context, words)

        assertEquals("legal winner thank", clipboard.primaryClip!!.getItemAt(0).text.toString())
        assertTrue(clipboard.primaryClip!!.description.extras!!.getBoolean(SensitiveClip.EXTRA_IS_SENSITIVE))
        passTime(PhraseClipboard.CLEAR_AFTER_MILLIS - 1)
        assertEquals("legal winner thank", clipboard.primaryClip!!.getItemAt(0).text.toString())
        passTime(1)
        assertNull(clipboard.primaryClip)
    }

    @Test
    fun `something copied since is left alone`() {
        PhraseClipboard.copy(context, words)
        clipboard.setPrimaryClip(SensitiveClip.plainText("another text"))

        passTime(PhraseClipboard.CLEAR_AFTER_MILLIS)

        assertEquals("another text", clipboard.primaryClip!!.getItemAt(0).text.toString())
    }
}
