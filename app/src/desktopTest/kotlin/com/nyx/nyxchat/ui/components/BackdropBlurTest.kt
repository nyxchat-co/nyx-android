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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.domain.model.ThemeMode
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import com.nyx.nyxchat.ui.theme.NyxTheme
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeEffect
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

@OptIn(ExperimentalTestApi::class)
class BackdropBlurTest {

    private data class Layout(val stripesFrom: Int = 0, val upper: DpOffset = DpOffset(50.dp, 50.dp), val glass: DpOffset = DpOffset.Zero, val mode: ThemeMode = ThemeMode.LIGHT)

    private var layout by mutableStateOf(Layout())

    @Test
    fun `the blur is the picture Haze draws, also once something moved or the theme changed`() = runComposeUiTest {
        var blur by mutableStateOf<Modifier.(HazeState) -> Modifier>({ hazeEffect(it) })
        setContent { Scene { blur(it) } }
        val haze = STEPS.mapValues { (_, step) -> scene(step) }

        blur = { backdropBlur(it) }

        STEPS.forEach { (name, step) ->
            val expected = haze.getValue(name)
            val actual = scene(step)
            val off = expected.differenceTo(actual, step, blurred = true)
            assertTrue("$name: off by $off", off <= 2 / 255f)
            assertTrue("$name: the rest of the scene differs", expected.differenceTo(actual, step, blurred = false) == 0f)
        }
        val start = haze.getValue("start")
        (haze - "start" - "the glass moved").forEach { (name, picture) ->
            assertTrue("$name: the glass shows nothing of it", start.differenceTo(picture, Layout(), blurred = true) > 0.2f)
        }
    }

    @Test
    fun `a node that is no longer attached is placed and drawn without a crash`() = runComposeUiTest {
        val node = (Modifier.backdropBlur(HazeState()) as ModifierNodeElement<*>).create()
        var shown by mutableStateOf(true)
        lateinit var gone: LayoutCoordinates
        var drawn = false
        setContent {
            if (shown) Box(Modifier.size(10.dp).onGloballyPositioned { gone = it })
            Box(
                Modifier.size(20.dp).drawWithContent {
                    with(node as DrawModifierNode) { this@drawWithContent.draw() }
                    drawn = true
                },
            )
        }
        waitForIdle()
        shown = false
        waitForIdle()
        onRoot().captureToImage()

        assertTrue(drawn)
        assertFalse(gone.isAttached)
        (node as GlobalPositionAwareModifierNode).onGloballyPositioned(gone)
    }

    /** Two sources one over the other with glass inside the upper, and glass at the corner of the window and over the edge of the upper one. */
    @Composable
    private fun Scene(blur: Modifier.(HazeState) -> Modifier) = MyApplicationTheme(layout.mode) {
        val haze = rememberHazeState()
        val colors = NyxTheme.colors
        Box(Modifier.size(200.dp).testTag(SCENE)) {
            Box(Modifier.offset(layout.upper.x, layout.upper.y).size(80.dp).hazeSource(haze, zIndex = 1f).background(Color.Red)) {
                Box(Modifier.offset(50.dp, 5.dp).size(20.dp).blur(haze))
            }
            Box(
                Modifier.matchParentSize().hazeSource(haze).background(colors.background).drawBehind {
                    for (x in layout.stripesFrom until size.width.toInt() step 80) drawRect(colors.content, Offset(x.toFloat(), 0f), Size(40f, size.height))
                },
            )
            Box(Modifier.offset(layout.glass.x, layout.glass.y).size(70.dp).blur(haze))
            Box(Modifier.offset(100.5.dp + layout.glass.x, 90.dp + layout.glass.y).size(60.dp).clip(CircleShape).blur(haze))
        }
    }

    private fun ComposeUiTest.scene(step: Layout): PixelMap {
        layout = step
        waitForIdle()
        return onNodeWithTag(SCENE).captureToImage().toPixelMap()
    }

    /** The largest step of one channel between the two pictures, in the three glasses of [layout] or beside them. */
    private fun PixelMap.differenceTo(other: PixelMap, layout: Layout, blurred: Boolean): Float {
        val (glassX, glassY) = layout.glass.run { x.value.toInt() to y.value.toInt() }
        val (upperX, upperY) = layout.upper.run { x.value.toInt() to y.value.toInt() }
        val glasses = listOf(
            IntRect(IntOffset(glassX, glassY), IntSize(70, 70)),
            IntRect(IntOffset(100 + glassX, 90 + glassY), IntSize(62, 61)),
            IntRect(IntOffset(upperX + 50, upperY + 5), IntSize(21, 21)),
        )
        var largest = 0f
        for (x in 0 until width) {
            for (y in 0 until height) {
                if (glasses.any { it.contains(IntOffset(x, y)) } != blurred) continue
                val a = this[x, y]
                val b = other[x, y]
                largest = maxOf(largest, abs(a.red - b.red), abs(a.green - b.green), abs(a.blue - b.blue))
            }
        }
        return largest
    }

    private companion object {
        const val SCENE = "scene"

        val STEPS = mapOf(
            "start" to Layout(),
            "the stripes moved" to Layout(stripesFrom = 40),
            "the upper source moved" to Layout(upper = DpOffset(20.dp, 30.dp)),
            "the glass moved" to Layout(glass = DpOffset(40.dp, 45.dp)),
            "the theme changed" to Layout(mode = ThemeMode.DARK),
        )
    }
}
