package com.nyx.nyxchat.ui.call

import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.call.CallController
import com.nyx.nyxchat.domain.call.CallControls
import com.nyx.nyxchat.domain.call.CallIds
import com.nyx.nyxchat.domain.call.CallVideo
import com.nyx.nyxchat.domain.call.model.CallDirection
import com.nyx.nyxchat.domain.call.model.CallPhase
import com.nyx.nyxchat.domain.call.model.CallPresentation
import com.nyx.nyxchat.domain.call.model.CallState
import com.nyx.nyxchat.domain.call.model.CallView
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import com.nyx.nyxchat.utils.PlatformView
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class CallScreenOnTest {

    private class Case(val remote: Boolean, val local: Boolean, val phase: CallPhase, val presentation: CallPresentation, val staysOn: Boolean)

    @Test
    fun `the screen stays on while the call shows video from either side`() {
        val cases = listOf(
            Case(remote = false, local = false, CallPhase.ACTIVE, CallPresentation.NAMED, staysOn = false),
            Case(remote = true, local = false, CallPhase.ACTIVE, CallPresentation.NAMED, staysOn = true),
            Case(remote = false, local = true, CallPhase.RECONNECTING, CallPresentation.NAMED, staysOn = true),
            // A locked phone shows no picture, and the call is over
            Case(remote = true, local = true, CallPhase.ACTIVE, CallPresentation.GENERIC, staysOn = false),
            Case(remote = true, local = true, CallPhase.ENDED, CallPresentation.NAMED, staysOn = false),
        )
        for (case in cases) {
            val pictures: CallVideo = mock {
                on { remoteVideoLive } doReturn MutableStateFlow(case.remote)
                on { localVideo } doReturn MutableStateFlow(case.local)
                on { createView(any(), any(), any()) } doAnswer { PlatformView(it.getArgument(0)) }
            }
            val view = CallView(CallIds.LOW_ID, CallDirection.INCOMING, case.presentation, "chat", null, null, null, null, false)
            val controller: CallController = mock {
                on { state } doReturn MutableStateFlow(CallState(case.phase, call = view))
                on { controls } doReturn MutableStateFlow(CallControls())
                on { video } doReturn pictures
            }
            val viewModel = CallViewModel({ controller }, mock())
            ComposeSemanticsHost { MyApplicationTheme { CallRoot(viewModel, onClose = {}) } }.use { host ->
                assertEquals("remote=${case.remote} local=${case.local} ${case.phase} ${case.presentation}", case.staysOn, host.keepsScreenOn)
            }
        }
    }
}
