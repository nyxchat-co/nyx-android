package com.nyx.nyxchat.ui.call

import android.Manifest
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.call.CallController
import com.nyx.nyxchat.domain.call.CallControls
import com.nyx.nyxchat.domain.call.CallEvent
import com.nyx.nyxchat.domain.call.CallIds
import com.nyx.nyxchat.domain.call.CallVideo
import com.nyx.nyxchat.domain.call.model.CallDirection
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallPhase
import com.nyx.nyxchat.domain.call.model.CallPresentation
import com.nyx.nyxchat.domain.call.model.CallState
import com.nyx.nyxchat.domain.call.model.CallView
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.FakePermissionDialog
import com.nyx.nyxchat.ui.inapp.InAppNotifier
import com.nyx.nyxchat.ui.inapp.LocalInAppNotifier
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/** The strip of a second caller on the call screen. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class SecondCallerTest {

    private val call = MutableStateFlow(CallState())
    private val events = mutableListOf<CallEvent>()
    private val pictures: CallVideo = mock {
        on { remoteVideoLive } doReturn MutableStateFlow(false)
        on { localVideo } doReturn MutableStateFlow(false)
    }
    private val controller: CallController = mock {
        on { state } doReturn call
        on { controls } doReturn MutableStateFlow(CallControls())
        on { video } doReturn pictures
        onBlocking { handle(any()) } doAnswer { events.add(it.getArgument(0)) }
    }

    private fun screen(compact: Boolean = false): ComposeSemanticsHost {
        val viewModel = CallViewModel({ controller }, mock())
        return ComposeSemanticsHost {
            FakePermissionDialog(mapOf(Manifest.permission.RECORD_AUDIO to true)).Provide {
                CompositionLocalProvider(LocalInAppNotifier provides InAppNotifier()) {
                    MyApplicationTheme { CallRoot(viewModel, onClose = {}, compact = compact) }
                }
            }
        }
    }

    private fun talking(warns: Boolean = false) = CallState(
        CallPhase.ACTIVE,
        call = CallView(CallIds.LOW_ID, CallDirection.INCOMING, CallPresentation.NAMED, "conv-bob", CallMedia.AUDIO, CallMedia.AUDIO, CallMedia.AUDIO, false, false),
        waiting = CallView(CallIds.MID_ID, CallDirection.INCOMING, CallPresentation.NAMED, "conv-carol", CallMedia.VIDEO, null, null, false, false, warns = warns),
    )

    private val announced = "Incoming call"

    private fun ComposeSemanticsHost.showsStrip() = hasText(announced)

    @Test
    fun `the strip names nobody, is announced, and goes with the second caller`() {
        call.value = talking().copy(waiting = null)
        screen().use { host ->
            assertFalse(host.showsStrip())

            call.value = talking()
            host.settle()
            assertTrue(host.showsStrip())
            assertEquals(LiveRegionMode.Polite, generateSequence(host.nodeWithText(announced)) { it.parent }.firstNotNullOfOrNull { it.config.getOrNull(SemanticsProperties.LiveRegion) })

            call.value = talking().copy(waiting = null)
            host.settle()
            assertFalse(host.showsStrip())
        }
        call.value = talking()
        screen(compact = true).use { assertFalse("in picture-in-picture", it.showsStrip()) }
    }

    @Test
    fun `Decline turns the second caller away, and Answer takes them after the IP warning where there is one`() {
        for (warns in listOf(false, true)) {
            call.value = talking(warns)
            events.clear()
            screen().use { host ->
                host.click(host.nodeWithContentDescription("Decline"))
                host.click(host.nodeWithContentDescription("Answer"))
                if (warns) {
                    assertEquals("nothing goes out before the warning", listOf<CallEvent>(CallEvent.DeclineWaiting), events)
                    ShadowDialog.getLatestDialog().click("Answer anyway")
                    host.settle()
                }
                assertEquals(listOf(CallEvent.DeclineWaiting, CallEvent.EndAndAnswerWaiting(CallIds.MID_ID, warned = warns)), events)
            }
        }
    }
}
