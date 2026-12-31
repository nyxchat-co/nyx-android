package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import com.nyx.nyxchat.ui.theme.NyxTheme
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

@OptIn(ExperimentalTestApi::class)
class BackdropBlurTest {

    private var stripesFrom by mutableStateOf(0)

    @Test
    fun `the blur is the picture Haze draws, also once what lies behind it moved`() = runComposeUiTest {
        var blur by mutableStateOf<Modifier.(HazeState) -> Modifier>({ hazeEffect(it) })
        setContent { Scene { blur(it) } }
        val haze = moving()

        blur = { backdropBlur(it) }
        val own = moving()

        assertTrue("the glass shows what moves behind it", haze.first().differenceTo(haze.last()) > 0.2f)
        haze.zip(own).forEach { (expected, actual) ->
            assertTrue("off by ${expected.differenceTo(actual)}", expected.differenceTo(actual) <= 2 / 255f)
            assertTrue("the rest of the scene differs", expected.differenceTo(actual, blurred = false) == 0f)
        }
    }

    private fun ComposeUiTest.moving(): List<PixelMap> = listOf(0, 40).map {
        stripesFrom = it
        scene()
    }

    /** Two sources one over the other with glass inside the upper, and glass at the corner of the window and over the edge of the upper one. */
    @Composable
    private fun Scene(blur: Modifier.(HazeState) -> Modifier) = MyApplicationTheme {
        val haze = rememberHazeState()
        val colors = NyxTheme.colors
        Box(Modifier.size(200.dp).testTag(SCENE)) {
            Box(Modifier.offset(50.dp, 50.dp).size(80.dp).hazeSource(haze, zIndex = 1f).background(Color.Red)) {
                Box(Modifier.offset(50.dp, 5.dp).size(20.dp).blur(haze))
            }
            Box(
                Modifier.matchParentSize().hazeSource(haze).background(colors.background).drawBehind {
                    for (x in stripesFrom until size.width.toInt() step 80) drawRect(colors.content, Offset(x.toFloat(), 0f), Size(40f, size.height))
                },
            )
            Box(Modifier.size(70.dp).blur(haze))
            Box(Modifier.offset(100.5.dp, 90.dp).size(60.dp).clip(CircleShape).blur(haze))
        }
    }

    private fun ComposeUiTest.scene(): PixelMap {
        waitForIdle()
        return onNodeWithTag(SCENE).captureToImage().toPixelMap()
    }

    /** The largest step of one channel between the two pictures, in the three glasses or beside them. */
    private fun PixelMap.differenceTo(other: PixelMap, blurred: Boolean = true): Float {
        var largest = 0f
        for (x in 0 until width) {
            for (y in 0 until height) {
                val inGlass = (x < 70 && y < 70) || (x in 100..161 && y in 90..150) || (x in 100..120 && y in 55..75)
                if (inGlass != blurred) continue
                val a = this[x, y]
                val b = other[x, y]
                largest = maxOf(largest, abs(a.red - b.red), abs(a.green - b.green), abs(a.blue - b.blue))
            }
        }
        return largest
    }

    private companion object {
        const val SCENE = "scene"
    }
}
