package com.nyx.nyxchat.ui.components

import android.content.ClipDescription
import android.os.Build
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.architecture.LayerSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Text the app copies is marked sensitive, under the API 33 key and its compat spelling. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class SensitiveClipTest {

    @Test
    fun `should mark a copied text sensitive and keep the text`() {
        val clip = SensitiveClip.plainText("https://example.org/a")

        assertEquals("https://example.org/a", clip.getItemAt(0).text.toString())
        assertTrue(clip.description.extras!!.getBoolean("android.content.extra.IS_SENSITIVE"))
    }

    @Test
    fun `should use the key the platform names from API 33`() {
        assertEquals("android.content.extra.IS_SENSITIVE", SensitiveClip.EXTRA_IS_SENSITIVE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            assertEquals(ClipDescription.EXTRA_IS_SENSITIVE, SensitiveClip.EXTRA_IS_SENSITIVE)
            assertTrue(SensitiveClip.plainText("x").description.extras!!.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE))
        }
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.TIRAMISU])
    fun `should carry the platform key on API 33`() {
        assertEquals(ClipDescription.EXTRA_IS_SENSITIVE, SensitiveClip.EXTRA_IS_SENSITIVE)
        assertTrue(SensitiveClip.plainText("x").description.extras!!.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE))
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.R])
    fun `should carry the compat key below API 33`() {
        assertTrue(SensitiveClip.plainText("x").description.extras!!.getBoolean("android.content.extra.IS_SENSITIVE"))
    }

    @Test
    fun `should be the only way the app puts text on the clipboard`() {
        val offenders = LayerSources.sources("ui").filter { it.extension == "kt" }.asSequence()
            .filter { it.name != "SensitiveClip.kt" }
            .filter { Regex("""ClipData\.newPlainText|ClipData\.newHtmlText""").containsMatchIn(LayerSources.blankComments(it.readText())) }
            .map { it.name }.toList()

        assertEquals(emptyList<String>(), offenders)
        assertTrue(LayerSources.blankComments(LayerSources.file("ui/chat/ChatScreenParts.kt").readText()).contains("sensitiveClipEntry"))
    }

    @Test
    fun `should mark sensitive what a clipboard wrapper is asked to store`() = kotlinx.coroutines.test.runTest {
        var stored: androidx.compose.ui.platform.ClipEntry? = null
        val platform = object : androidx.compose.ui.platform.Clipboard {
            override val nativeClipboard: android.content.ClipboardManager get() = error("not used")
            override suspend fun getClipEntry() = stored
            override suspend fun setClipEntry(clipEntry: androidx.compose.ui.platform.ClipEntry?) {
                stored = clipEntry
            }
        }

        SensitiveClipboard(platform).setClipEntry(androidx.compose.ui.platform.ClipEntry(android.content.ClipData.newPlainText(null, "part of it")))

        assertEquals("part of it", stored!!.clipData.getItemAt(0).text.toString())
        assertTrue(stored!!.clipData.description.extras!!.getBoolean("android.content.extra.IS_SENSITIVE"))
    }
}
