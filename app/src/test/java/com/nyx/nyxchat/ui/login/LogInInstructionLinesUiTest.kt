package com.nyx.nyxchat.ui.login

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import com.nyx.nyxchat.R
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The fingerprint page's instruction on a 360 dp phone, measured with Android's own line breaking. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = TestNyxChatApplication::class, qualifiers = "sr-w360dp-h800dp-xxhdpi")
class LogInInstructionLinesUiTest {

    @Test
    fun `no line of the Serbian instruction is a single word`() {
        for (fontScale in listOf(1.0f, 1.3f)) {
            RuntimeEnvironment.setFontScale(fontScale)
            val instruction = RuntimeEnvironment.getApplication().getString(R.string.login_touch_fingerprint_instruction)

            val lines = ComposeSemanticsHost {
                MyApplicationTheme { FingerprintColumn(onUsePinClick = {}, onFingerprintClick = {}) }
            }.use { host ->
                val layouts = mutableListOf<TextLayoutResult>()
                host.unmergedNodeWithText(instruction).config[SemanticsActions.GetTextLayoutResult].action!!(layouts)
                val layout = layouts.single()
                (0 until layout.lineCount).map { instruction.substring(layout.getLineStart(it), layout.getLineEnd(it)).trim() }
            }

            assertTrue("the instruction wraps at font scale $fontScale", lines.size > 1)
            assertTrue("a word on its own line at font scale $fontScale: $lines", lines.all { ' ' in it })
        }
    }
}
