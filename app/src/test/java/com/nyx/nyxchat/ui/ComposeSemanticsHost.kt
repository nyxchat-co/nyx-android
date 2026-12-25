package com.nyx.nyxchat.ui

import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.assertNotNull
import org.junit.Assert.fail
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/**
 * A composition on the JVM whose semantics tree a test can read and act on, without the Compose
 * test rule, which is declared for instrumented tests only.
 *
 * A resumed Robolectric activity hosts a [ComposeView] driven by a [Recomposer] this host owns, on
 * a [BroadcastFrameClock] over `Dispatchers.Main`, as `NoPersonalizedLearningTest` does: Compose's
 * default window recomposer schedules itself once per batch of work on a process-wide dispatcher
 * that a test torn down mid-batch leaves starved for every later test. Nothing then delivers
 * snapshot changes by itself, which is why [settle] sends them before every frame.
 *
 * The nodes come from the merged semantics tree, as a screen reader and the Compose test rule read
 * it: a clickable row's label is the row's text, an icon's description its button's.
 */
internal class ComposeSemanticsHost(content: @Composable () -> Unit) : AutoCloseable {
    private val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
    private val clock = BroadcastFrameClock()
    private val scope = CoroutineScope(Dispatchers.Main + clock + Job())
    private val recomposer = Recomposer(scope.coroutineContext)
    private val composeView = ComposeView(controller.get())
    private var frameTimeNanos = 0L

    init {
        scope.launch { recomposer.runRecomposeAndApplyChanges() }
        composeView.setParentCompositionContext(recomposer)
        composeView.setContent(content)
        controller.get().setContentView(composeView)
        settle()
    }

    /** Delivers pending state changes and runs a few frames, enough for a change to recompose and apply. */
    fun settle() {
        repeat(SETTLE_FRAMES) {
            Snapshot.sendApplyNotifications()
            shadowOf(Looper.getMainLooper()).idle()
            frameTimeNanos += FRAME_NANOS
            clock.sendFrame(frameTimeNanos)
            shadowOf(Looper.getMainLooper()).idle()
            // Nothing draws here, and a draw is what lays out a tree whose size changed
            // (an AnimatedVisibility entering a loose box); lay it out as a frame would
            (composeView.getChildAt(0) as? RootForTest)?.measureAndLayoutForTest()
        }
    }

    /** Every node of the merged semantics tree, the root included. */
    fun nodes(): List<SemanticsNode> {
        val root = (composeView.getChildAt(0) as RootForTest).semanticsOwner.rootSemanticsNode
        val all = mutableListOf<SemanticsNode>()
        fun walk(node: SemanticsNode) {
            all += node
            node.children.forEach(::walk)
        }
        walk(root)
        return all
    }

    /**
     * Every node of the unmerged semantics tree, the root included. A `Text` keeps its own bounds and
     * its own text layout here, where the merged tree folds it into the clickable that holds it.
     */
    fun unmergedNodes(): List<SemanticsNode> {
        val root = (composeView.getChildAt(0) as RootForTest).semanticsOwner.unmergedRootSemanticsNode
        val all = mutableListOf<SemanticsNode>()
        fun walk(node: SemanticsNode) {
            all += node
            node.children.forEach(::walk)
        }
        walk(root)
        return all
    }

    /** The one node of the unmerged tree whose text is [text]. */
    fun unmergedNodeWithText(text: String): SemanticsNode {
        val matches = unmergedNodes().filter { node -> node.texts().any { it == text } }
        if (matches.size != 1) fail("expected one unmerged node with text '$text', found ${matches.size}")
        return matches.single()
    }

    /** The one node whose text is [text]. */
    fun nodeWithText(text: String): SemanticsNode = single("text '$text'") { node -> node.texts().any { it == text } }

    /** The one node whose content description is [description]. */
    fun nodeWithContentDescription(description: String): SemanticsNode = single("content description '$description'") { node ->
        node.config.getOrNull(SemanticsProperties.ContentDescription)?.any { it == description } == true
    }

    /** Whether any node carries [text]. */
    fun hasText(text: String): Boolean = nodes().any { node -> node.texts().any { it == text } }

    /** Moves the main looper's clock on by [millis], running what falls due, a `delay` among it, and lets the composition settle. */
    fun advanceTimeBy(millis: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))
        settle()
    }

    /** Takes the activity through a pause and back to resumed, and lets the composition settle. */
    fun pauseAndResume() {
        controller.pause().resume()
        settle()
    }

    /** Performs [node]'s click action and lets the composition settle. */
    fun click(node: SemanticsNode) {
        val action = node.config.getOrNull(SemanticsActions.OnClick)?.action
        assertNotNull("the node has no click action", action)
        action!!()
        settle()
    }

    /** Performs [node]'s IME action, as the keyboard's action key does, and lets the composition settle. */
    fun imeAction(node: SemanticsNode) {
        val action = node.config.getOrNull(SemanticsActions.OnImeAction)?.action
        assertNotNull("the node has no IME action", action)
        action!!()
        settle()
    }

    /** Performs [node]'s long-click action and lets the composition settle. */
    fun longClick(node: SemanticsNode) {
        val action = node.config.getOrNull(SemanticsActions.OnLongClick)?.action
        assertNotNull("the node has no long-click action", action)
        action!!()
        settle()
    }

    /** The view the composition draws in, which holds what it sets on the window, its system gesture exclusion among them. */
    val view: View
        get() = composeView.getChildAt(0)

    /** The window keeps the screen from sleeping. */
    val keepsScreenOn: Boolean
        get() = controller.get().window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0

    /** Dispatches [event] to the composition as the window would, recycles it, and lets the composition settle. */
    fun touch(event: MotionEvent) {
        composeView.dispatchTouchEvent(event)
        event.recycle()
        settle()
    }

    override fun close() {
        composeView.disposeComposition()
        recomposer.cancel()
        scope.cancel()
        controller.pause().stop().destroy()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun single(what: String, predicate: (SemanticsNode) -> Boolean): SemanticsNode {
        val matches = nodes().filter(predicate)
        if (matches.size != 1) fail("expected one node with $what, found ${matches.size}")
        return matches.single()
    }

    private fun SemanticsNode.texts(): List<String> = config.getOrNull(SemanticsProperties.Text)?.map { it.text }.orEmpty()

    private companion object {
        const val SETTLE_FRAMES = 3
        const val FRAME_NANOS = 16_000_000L
    }
}

/** Whether this node is announced disabled. */
internal val SemanticsNode.isDisabled: Boolean
    get() = config.contains(SemanticsProperties.Disabled)

/** This node's state description, or null. */
internal val SemanticsNode.stateDescription: String?
    get() = config.getOrNull(SemanticsProperties.StateDescription)
