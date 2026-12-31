package com.nyx.nyxchat.ui.components

import android.accessibilityservice.AccessibilityServiceInfo
import android.os.Bundle
import android.os.SystemClock
import android.view.MotionEvent
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The rules of the shared tab header, over a list of 50 dp rows. At xhdpi a dp is two pixels. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = TestNyxChatApplication::class, qualifiers = "w360dp-h640dp-xhdpi")
class TabHeaderTest {

    private val list = LazyListState()
    private val rows = mutableStateListOf<Int>()
    private val tapped = mutableListOf<Int>()
    private var title = "Title"
    private var picking by mutableStateOf(false)
    private var barHeight = Dp.Unspecified
    private var extras = false

    @Test
    fun `the header goes from large to small over the difference of its two heights`() {
        data class Case(val scrolled: Int, val difference: Int, val collapse: Float)
        listOf(
            Case(0, 40, 0f),
            Case(10, 40, 0.25f),
            Case(20, 40, 0.5f),
            Case(40, 40, 1f),
            Case(4_000, 40, 1f),
            Case(Int.MAX_VALUE, 40, 1f),
            Case(-8, 40, 0f),
            // Not laid out yet
            Case(30, 0, 0f),
        ).forEach { case ->
            assertEquals("$case", case.collapse, tabHeaderCollapse(case.scrolled, case.difference), 0.001f)
        }
    }

    @Test
    fun `the title follows the finger from 36 at the top to 24 past the difference`() {
        show(rows = 30) { host ->
            val large = host.titleBounds()
            assertEquals("centred in 88 dp", 88f, large.center.y, 1f)

            host.scrollBy(20f)
            val between = host.titleBounds()
            assertEquals("centred in 78 dp", 78f, between.center.y, 1f)
            assertEquals(large.height * 5 / 6, between.height, 1f)

            host.scrollBy(20f)
            val small = host.titleBounds()
            assertEquals("centred in 68 dp", 68f, small.center.y, 1f)
            assertEquals(large.height * 2 / 3, small.height, 1f)

            host.scrollBy(600f)
            assertEquals(small, host.titleBounds())
        }
    }

    @Test
    fun `the header moves neither the list nor the rows in it`() {
        show(rows = 30) { host ->
            assertEquals("under the large header", 176f, host.rowTop(0), 1f)

            host.scrollBy(10f)
            assertEquals(166f, host.rowTop(0), 1f)

            host.scrollBy(30f)
            assertEquals("at the bottom of the small header", 136f, host.rowTop(0), 1f)
        }
    }

    @Test
    fun `a list a little longer than the screen stops partway and does not flip`() {
        // 88 dp of header and 8 rows of 50 dp are 8 dp more than the 480 dp of the tab
        show(rows = 8) { host ->
            val large = host.titleBounds().height

            host.scrollBy(500f)
            val atEnd = host.titleBounds().height
            repeat(20) { host.settle() }

            assertEquals(16, list.firstVisibleItemScrollOffset)
            assertEquals("two fifths of the way", large * (1 - 0.4f / 3), atEnd, 1f)
            assertEquals(atEnd, host.titleBounds().height, 0.01f)
        }
    }

    @Test
    fun `a list that does not scroll stays large`() {
        show(rows = 3) { host ->
            val large = host.titleBounds()

            host.scrollBy(500f)

            assertEquals(large, host.titleBounds())
        }
    }

    @Test
    fun `a list left and returned to shows the header of its position`() {
        rows.addAll(0 until 30)
        var shown by mutableStateOf(true)
        ComposeSemanticsHost {
            MyApplicationTheme {
                val saved = rememberSaveableStateHolder()
                if (shown) saved.SaveableStateProvider("tab") { Tab(rememberLazyListState()) }
            }
        }.use { host ->
            val large = host.titleBounds().height
            val scroller = host.nodes().first { it.config.contains(SemanticsProperties.VerticalScrollAxisRange) }
            scroller.config[SemanticsActions.ScrollBy].action?.invoke(0f, 600f)
            repeat(20) { host.settle() }

            shown = false
            host.settle()
            shown = true
            host.settle()

            assertEquals(large * 2 / 3, host.titleBounds().height, 1f)
        }
    }

    @Test
    fun `a row that arrives above the first one leaves the title large and is on screen`() {
        show(rows = 30) { host ->
            val large = host.titleBounds()

            rows.add(0, 99)
            host.settle()

            assertEquals(large, host.titleBounds())
            assertEquals(176f, host.rowTop(99), 1f)
        }
    }

    @Test
    fun `a row that arrives while the header is between its sizes leaves it there`() {
        show(rows = 30) { host ->
            host.scrollBy(20f)
            val between = host.titleBounds()

            rows.add(0, 99)
            host.settle()

            assertEquals(between, host.titleBounds())
            assertEquals(156f, host.rowTop(99), 1f)
        }
    }

    @Test
    fun `the title is read once, as a heading, and the button keeps its size`() {
        show(rows = 30) { host ->
            fun check() {
                val titles = host.nodes().filter { node -> node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == title } == true }
                assertEquals(1, titles.size)
                assertTrue(titles.single().config.contains(SemanticsProperties.Heading))
                // The 40 dp button with its 48 dp touch target
                assertEquals(80f, host.nodeWithContentDescription("Act").boundsInRoot.height, 1f)
                assertEquals(96f, host.nodeWithContentDescription("Act").touchBoundsInRoot.height, 1f)
            }
            check()
            host.scrollBy(600f)
            check()
        }
    }

    @Test
    fun `a touch on the header reaches no row behind it, and one right under the small header does`() {
        show(rows = 30) { host ->
            host.scrollBy(600f)

            host.tap(x = 300f, y = 100f)
            assertEquals(emptyList<Int>(), tapped)

            // Under the small header's 136 px, within the 176 px the large one covered
            host.tap(x = 300f, y = 160f)
            assertEquals(1, tapped.size)
        }
    }

    @Test
    fun `picking rows puts its bar in the header's place without moving a row`() {
        show(rows = 30) { host ->
            picking = true
            host.settle()

            assertEquals(176f, host.rowTop(0), 1f)
            assertEquals(88f, host.unmergedNodeWithText("Picked").boundsInRoot.center.y, 1f)
            // Neither the title nor its button is on screen, so TalkBack reads neither
            assertTrue(host.nodes().none { node -> node.layoutInfo.isPlaced && node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == title } == true })
            assertTrue(host.nodes().none { node -> node.layoutInfo.isPlaced && node.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("Act") == true })
        }
    }

    @Test
    fun `a selection bar taller than the small header covers all of itself`() {
        barHeight = 80.dp
        show(rows = 30) { host ->
            host.scrollBy(600f)
            picking = true
            host.settle()

            // Below the small header's 136 px, still on the 160 px bar
            host.tap(x = 300f, y = 150f)
            assertEquals(emptyList<Int>(), tapped)
        }
    }

    @Test
    fun `a screen reader reads the title, then what stands under it, then the rows`() {
        extras = true
        turnScreenReaderOn()
        show(rows = 30) { host ->
            val order = host.readingOrderFrom(host.unmergedNodeWithText(title).id)

            val under = order.indexOf(host.nodeWithText("Filters").id)
            val row = order.indexOf(host.nodeWithText("row 0").id)
            assertTrue("title at 0, then $under, then $row", under in 1 until row)
        }
    }

    @Test
    fun `a screen reader reaches no row wholly behind the header or what stands under it`() {
        extras = true
        turnScreenReaderOn()
        show(rows = 30) { host ->
            // Row 3 ends 36 px down, behind the small title, and row 5 lies on the 100 px under it
            host.scrollBy(640f)

            assertFalse(host.reachable("row 3"))
            assertFalse(host.reachable("row 5"))
            assertTrue(host.reachable("row 6"))
        }
    }

    @Test
    fun `the Tab key goes to the header before the content under it`() {
        val focused = mutableListOf<String>()
        lateinit var focus: FocusManager
        ComposeSemanticsHost {
            focus = LocalFocusManager.current
            val header = rememberTabHeaderState { 0 }
            TabScaffold(state = header, header = { FocusStop("header", focused) }) { FocusStop("content", focused) }
        }.use { host ->
            focus.moveFocus(FocusDirection.Next)
            host.settle()
            focus.moveFocus(FocusDirection.Next)
            host.settle()

            assertEquals(listOf("header", "content"), focused)
        }
    }

    @Composable
    private fun FocusStop(name: String, focused: MutableList<String>) {
        Box(Modifier.size(100.dp).onFocusChanged { if (it.isFocused) focused += name }.focusTarget())
    }

    @Test
    fun `a title too wide for its place is drawn smaller, clear of the button`() {
        title = "Einstellungen und Benachrichtigungen"
        show(rows = 30) { host ->
            val room = host.nodeWithContentDescription("Act").boundsInRoot.left
            assertTrue(host.titleBounds().right <= room)

            host.scrollBy(600f)

            assertTrue(host.titleBounds().right <= room)
            assertEquals(68f, host.titleBounds().center.y, 1f)
        }
    }

    private fun show(rows: Int, block: (ComposeSemanticsHost) -> Unit) {
        this.rows.addAll(0 until rows)
        ComposeSemanticsHost { MyApplicationTheme { Tab(list) } }.use(block)
    }

    @Composable
    private fun Tab(state: LazyListState) = Box(Modifier.fillMaxSize()) { TabInBox(state) }

    @Composable
    private fun TabInBox(state: LazyListState) {
        val header = rememberTabHeaderState { state.offsetFromTop() }
        TabScaffold(
            state = header,
            // Shorter than the screen, so how far a list overflows it is known
            modifier = Modifier.height(480.dp),
            header = {
                TabHeader(
                    title = title,
                    state = header,
                    selection = if (picking) ({ Text("Picked", Modifier.height(barHeight)) }) else null,
                    actions = { IconButton(onClick = {}, modifier = Modifier.semantics { contentDescription = "Act" }) {} },
                )
                if (extras) {
                    TabHeaderExtras(header) { Text("Filters", Modifier.height(50.dp)) }
                }
            },
        ) {
            val shown = rows.toList()
            state.stayAtTop(header)
            LazyColumn(modifier = Modifier.fillMaxSize(), state = state, contentPadding = header.contentPadding()) {
                items(shown, key = { it }) { row ->
                    Text("row $row", modifier = Modifier.fillMaxWidth().height(50.dp).clickable { tapped += row })
                }
            }
        }
    }

    private fun turnScreenReaderOn() {
        val manager = shadowOf(RuntimeEnvironment.getApplication().getSystemService(AccessibilityManager::class.java))
        manager.setEnabled(true)
        manager.setEnabledAccessibilityServiceList(listOf(AccessibilityServiceInfo()))
    }

    /** Whether the view hands the row with [text] to a screen reader, which it does not for a node others cover. */
    private fun ComposeSemanticsHost.reachable(text: String): Boolean = view.accessibilityNodeProvider.createAccessibilityNodeInfo(nodeWithText(text).id) != null

    /** The nodes a screen reader goes through from [first] on, in its order, as the view tells it. */
    private fun ComposeSemanticsHost.readingOrderFrom(first: Int): List<Int> = generateSequence(first) { id ->
        val provider = view.accessibilityNodeProvider
        val info = provider.createAccessibilityNodeInfo(id) ?: return@generateSequence null
        provider.addExtraDataToAccessibilityNodeInfo(id, info, TRAVERSAL_BEFORE, Bundle())
        info.extras.getInt(TRAVERSAL_BEFORE, -1).takeIf { it != -1 }
    }.take(100).toList()

    private fun ComposeSemanticsHost.titleBounds(): Rect = unmergedNodeWithText(title).boundsInRoot

    private fun ComposeSemanticsHost.rowTop(row: Int): Float = nodeWithText("row $row").positionInRoot.y

    private fun ComposeSemanticsHost.scrollBy(pixels: Float) {
        list.dispatchRawDelta(pixels)
        settle()
    }

    private fun ComposeSemanticsHost.tap(x: Float, y: Float) {
        val down = SystemClock.uptimeMillis()
        val origin = IntArray(2).also { view.getLocationInWindow(it) }
        touch(MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, x + origin[0], y + origin[1], 0))
        advanceTimeBy(20)
        touch(MotionEvent.obtain(down, down + 40, MotionEvent.ACTION_UP, x + origin[0], y + origin[1], 0))
        advanceTimeBy(200)
    }

    private companion object {
        /** Compose puts the node read next into the extras under this key, for tests. */
        const val TRAVERSAL_BEFORE = "android.view.accessibility.extra.EXTRA_DATA_TEST_TRAVERSALBEFORE_VAL"
    }
}
