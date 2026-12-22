package com.nyx.nyxchat.ui.backup

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhraseGridUiTest {
    private val words = listOf(
        "abandon", "absurd", "bachelor", "category", "dolphin", "evidence",
        "flavor", "genuine", "inspire", "mushroom", "remember", "december",
    )

    @Test
    fun `no word is cut at common widths and font scales`() {
        listOf(320 to 1f, 360 to 1f, 360 to 1.15f, 360 to 1.3f, 360 to 2f, 411 to 1.3f).forEach { (width, fontScale) ->
            ComposeSemanticsHost {
                MyApplicationTheme {
                    val density = LocalDensity.current
                    CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                        Box(Modifier.requiredWidth(width.dp).padding(horizontal = Dimensions.contentPaddingHorizontal)) {
                            PhraseGrid(words)
                        }
                    }
                }
            }.use { host ->
                val layouts = host.unmergedNodes().mapNotNull { it.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action }.map { read ->
                    mutableListOf<TextLayoutResult>().also { read(it) }.single()
                }
                assertEquals("a number and a word per cell at ${width}dp, font $fontScale", 2 * words.size, layouts.size)
                layouts.forEach {
                    val room = it.layoutInput.constraints.maxWidth
                    assertTrue("'${it.layoutInput.text}' needs ${it.multiParagraph.maxIntrinsicWidth}px of $room at ${width}dp, font $fontScale", it.multiParagraph.maxIntrinsicWidth <= room)
                }
            }
        }
    }
}
