package com.nyx.nyxchat.ui.components

import android.os.Looper
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.activity.ComponentActivity
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.platform.PlatformTextInputSession
import com.nyx.nyxchat.TestNyxChatApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * [NoPersonalizedLearning] is what keeps a whistle out of the source's keyboard dictionary, so the
 * three things that make it work are pinned here: the request wrapper sets the flag without
 * disturbing anything else, the interceptor keeps one identity across recompositions (a new one
 * restarts the keyboard session), and a real focused `BasicTextField` hands the keyboard an
 * [EditorInfo] that carries the flag only while the wrapper is enabled.
 */
@OptIn(ExperimentalComposeUiApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class NoPersonalizedLearningTest {

    // region Request wrapper

    @Test
    fun `should set the no personalised learning flag on the editor info`() {
        // Given a request that fills in the editor info like a text field does
        val original = FakeRequest()

        // When the wrapped request creates its input connection
        val editorInfo = EditorInfo()
        original.withNoPersonalizedLearning().createInputConnection(editorInfo)

        // Then the editor info asks the keyboard not to learn from it
        assertTrue(editorInfo.imeOptions.hasFlag(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING))
    }

    @Test
    fun `should keep every bit the original request wrote`() {
        val editorInfo = EditorInfo()

        FakeRequest().withNoPersonalizedLearning().createInputConnection(editorInfo)

        assertEquals(
            ORIGINAL_IME_OPTIONS or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING,
            editorInfo.imeOptions,
        )
    }

    @Test
    fun `should return the original input connection`() {
        val original = FakeRequest()

        val connection = original.withNoPersonalizedLearning().createInputConnection(EditorInfo())

        assertSame(original.connection, connection)
    }

    @Test
    fun `should create the original input connection exactly once`() {
        val original = FakeRequest()

        original.withNoPersonalizedLearning().createInputConnection(EditorInfo())

        assertEquals(1, original.createCount)
    }

    // endregion

    // region Interceptor

    @Test
    fun `should hand back the same interceptor instance for the same enabled value`() {
        // A different instance restarts the keyboard session, and the composers recompose on
        // every keystroke.
        assertSame(noPersonalizedLearningInterceptor(true), noPersonalizedLearningInterceptor(true))
        assertSame(noPersonalizedLearningInterceptor(false), noPersonalizedLearningInterceptor(false))
    }

    @Test
    fun `should swap the interceptor when enabled changes`() {
        assertNotSame(noPersonalizedLearningInterceptor(true), noPersonalizedLearningInterceptor(false))
    }

    @Test
    fun `should forward a flagged request when enabled`() {
        // Given the enabled interceptor and a request that sets no flags of its own
        val request = FakeRequest(imeOptions = 0)
        val session = CapturingSession()

        // When a text field starts its input session through it
        startThrough(noPersonalizedLearningInterceptor(true), request, session)

        // Then the next handler receives a request whose editor info carries the flag
        val forwarded = requireNotNull(session.started) { "the interceptor forwarded nothing" }
        val editorInfo = EditorInfo()
        forwarded.createInputConnection(editorInfo)
        assertEquals(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING, editorInfo.imeOptions)
    }

    @Test
    fun `should forward the untouched request when disabled`() {
        val request = FakeRequest()
        val session = CapturingSession()

        startThrough(noPersonalizedLearningInterceptor(false), request, session)

        assertSame(request, session.started)
    }

    // endregion

    // region Real text field

    @Test
    fun `should flag the editor info of a focused text field inside the wrapper`() {
        val imeOptions = focusedFieldImeOptions(enabled = true)

        assertTrue(imeOptions.hasFlag(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING))
    }

    @Test
    fun `should leave the editor info of a focused text field alone when disabled`() {
        // Direct and group chats keep the keyboard's default behaviour.
        val imeOptions = focusedFieldImeOptions(enabled = false)

        assertEquals(0, imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING)
    }

    @Test
    fun `should keep one input session while the wrapper recomposes and restart it when enabled flips`() {
        // Given a focused field inside the wrapper, with a counting interceptor above it that sees
        // every session the wrapper starts
        var text by mutableStateOf("")
        var enabled by mutableStateOf(true)
        var sessionStarts = 0
        val counting = PlatformTextInputInterceptor { request, nextHandler ->
            sessionStarts++
            nextHandler.startInputMethod(request)
        }
        val focusRequester = FocusRequester()
        OwnedComposition {
            // A composable lambda keeps its identity across recompositions, so a plain trailing
            // lambda would recompose only the field and skip the wrapper. Handing the wrapper a
            // new lambda per keystroke recomposes NoPersonalizedLearning itself, which is the case
            // where a fresh interceptor instance would restart the session.
            val currentText = text
            val field: @Composable () -> Unit = remember(currentText) {
                {
                    BasicTextField(
                        value = currentText,
                        onValueChange = { text = it },
                        modifier = Modifier.focusRequester(focusRequester),
                    )
                }
            }
            InterceptPlatformTextInput(interceptor = counting) {
                NoPersonalizedLearning(enabled = enabled, content = field)
            }
        }.use { composition ->
            focusRequester.requestFocus()
            composition.settle()
            assertEquals(1, sessionStarts)

            // When the text changes a few times, as it does on every keystroke
            listOf("W", "Wh", "Whi").forEach { typed ->
                text = typed
                composition.settle()
            }

            // Then the session is the one started on focus
            assertEquals(1, sessionStarts)

            // And switching the wrapper off restarts it exactly once, so the keyboard sees the
            // new flags
            enabled = false
            composition.settle()
            assertEquals(2, sessionStarts)
        }
    }

    // endregion

    /**
     * Composes a focused `BasicTextField` inside [NoPersonalizedLearning], then asks the Compose
     * view for its input connection the way the platform does when the keyboard attaches.
     */
    private fun focusedFieldImeOptions(enabled: Boolean): Int {
        val focusRequester = FocusRequester()
        return OwnedComposition {
            NoPersonalizedLearning(enabled = enabled) {
                BasicTextField(
                    value = "",
                    onValueChange = {},
                    modifier = Modifier.focusRequester(focusRequester),
                )
            }
        }.use { composition ->
            focusRequester.requestFocus()
            composition.settle()

            val editorInfo = EditorInfo()
            val connection = composition.hostView.onCreateInputConnection(editorInfo)
            assertNotNull("the focused field started no input session", connection)
            editorInfo.imeOptions
        }
    }

    private fun startThrough(
        interceptor: PlatformTextInputInterceptor,
        request: PlatformTextInputMethodRequest,
        session: CapturingSession,
    ) {
        assertThrows(SessionStarted::class.java) {
            runBlocking { interceptor.interceptStartInputMethod(request, session) }
        }
    }

    private fun Int.hasFlag(flag: Int): Boolean = this and flag == flag

    /** Writes [imeOptions] outright, the way Compose's own request does. */
    private class FakeRequest(
        private val imeOptions: Int = ORIGINAL_IME_OPTIONS,
    ) : PlatformTextInputMethodRequest {
        val connection: InputConnection = mock()
        var createCount = 0
            private set

        override fun createInputConnection(outAttributes: EditorInfo): InputConnection {
            createCount++
            outAttributes.imeOptions = imeOptions
            return connection
        }
    }

    /** Records the request it is asked to start, then ends the call the only way `Nothing` can. */
    private class CapturingSession : PlatformTextInputSession {
        var started: PlatformTextInputMethodRequest? = null
            private set

        override val view: View
            get() = error("The interceptor under test reads no view")

        override suspend fun startInputMethod(request: PlatformTextInputMethodRequest): Nothing {
            started = request
            throw SessionStarted()
        }
    }

    private class SessionStarted : RuntimeException()

    /**
     * A resumed activity whose Compose content runs on a [Recomposer] this test owns, driven by a
     * [BroadcastFrameClock] on `Dispatchers.Main`.
     *
     * Compose's default window recomposer runs on a process-wide main-thread dispatcher that
     * schedules itself once per batch of work. A Robolectric test elsewhere in this JVM that tears
     * down with that schedule still queued leaves the dispatcher starved for every later test, so
     * these compositions stay off it. Nothing then delivers snapshot changes by itself, which is
     * why [settle] sends them before every frame.
     */
    private class OwnedComposition(content: @Composable () -> Unit) : AutoCloseable {
        private val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        private val clock = BroadcastFrameClock()
        private val scope = CoroutineScope(Dispatchers.Main + clock + Job())
        private val recomposer = Recomposer(scope.coroutineContext)
        private val composeView = ComposeView(controller.get())
        private var frameTimeNanos = 0L

        /** The view Compose renders into, which the keyboard asks for an input connection. */
        val hostView: View
            get() = composeView.getChildAt(0)

        init {
            scope.launch { recomposer.runRecomposeAndApplyChanges() }
            composeView.setParentCompositionContext(recomposer)
            composeView.setContent(content)
            controller.get().setContentView(composeView)
            settle()
        }

        /**
         * Delivers pending state changes and runs [SETTLE_FRAMES] frames: enough for a change to
         * recompose, apply, and reach the input sessions it starts or restarts.
         */
        fun settle() {
            repeat(SETTLE_FRAMES) {
                Snapshot.sendApplyNotifications()
                shadowOf(Looper.getMainLooper()).idle()
                frameTimeNanos += FRAME_NANOS
                clock.sendFrame(frameTimeNanos)
                shadowOf(Looper.getMainLooper()).idle()
            }
        }

        override fun close() {
            composeView.disposeComposition()
            recomposer.cancel()
            scope.cancel()
            controller.pause().stop().destroy()
            shadowOf(Looper.getMainLooper()).idle()
        }

        private companion object {
            const val SETTLE_FRAMES = 3
            const val FRAME_NANOS = 16_000_000L
        }
    }

    private companion object {
        const val ORIGINAL_IME_OPTIONS = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_ENTER_ACTION
    }
}
