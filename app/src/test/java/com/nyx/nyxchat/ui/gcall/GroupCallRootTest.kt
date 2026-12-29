package com.nyx.nyxchat.ui.gcall

import android.Manifest
import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.gcall.GroupCall
import com.nyx.nyxchat.domain.gcall.GroupCallController
import com.nyx.nyxchat.domain.gcall.GroupCallControls
import com.nyx.nyxchat.domain.gcall.GroupCallJoin
import com.nyx.nyxchat.domain.gcall.GroupCallMedia
import com.nyx.nyxchat.domain.gcall.GroupCallOrigin
import com.nyx.nyxchat.domain.gcall.GroupCallParticipant
import com.nyx.nyxchat.domain.gcall.GroupCallPhase
import com.nyx.nyxchat.domain.gcall.GroupCallState
import com.nyx.nyxchat.domain.gcall.GroupCallStatus
import com.nyx.nyxchat.domain.gcall.GroupCallVideo
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class GroupCallRootTest {

    /** The calls joined, each with whether its sheet was confirmed. */
    private val joined = mutableListOf<Pair<String, Boolean>>()

    private val controller: GroupCallController = mock {
        on { state } doReturn MutableStateFlow(GroupCallState())
        onBlocking { worksHere() } doReturn true
        onBlocking { callOf(any()) } doAnswer { call(it.getArgument(0)) }
        onBlocking { needsWarning("group of asked") } doReturn true
        onBlocking { needsWarning("group of direct") } doReturn false
        onBlocking { join(any(), any()) } doAnswer {
            joined += it.getArgument<GroupCallJoin>(0).callId to it.getArgument<Boolean>(1)
            null
        }
    }
    private val auth: AuthenticationStateManager = mock { on { isLocked } doReturn MutableStateFlow(false) }

    private fun call(id: String) = GroupCall(id, "group of $id", "did:peer:2.s", GroupCallMedia.AUDIO, GroupCallStatus.LIVE, ByteArray(32), 0, 0, null, ownStart = false, joinedAtMs = null)

    @Test
    fun `the screen stays on while the group call shows video from either side, and not under the app lock`() {
        val other = GroupCallParticipant("pid", "did:peer:2.o", "Other", null, muted = false, camera = false, speaking = false, proven = true)
        val audio = GroupCallState(GroupCallPhase.ACTIVE, participants = listOf(other))
        val cases = listOf(
            Triple("audio", audio, false) to false,
            Triple("our camera", audio.copy(self = GroupCallControls(cameraOn = true)), false) to true,
            Triple("their camera", audio.copy(participants = listOf(other.copy(camera = true))), false) to true,
            Triple("their screen", audio.copy(screenSharer = "pid"), false) to true,
            Triple("locked", audio.copy(screenSharer = "pid"), true) to false,
            Triple("over", GroupCallState(GroupCallPhase.ENDED, participants = listOf(other.copy(camera = true))), false) to false,
        )
        val pictures: GroupCallVideo = mock {
            on { createView(any(), anyOrNull()) } doAnswer { View(it.getArgument(0)) }
            on { createScreenView(any(), any()) } doAnswer { View(it.getArgument(0)) }
        }
        for ((case, staysOn) in cases) {
            val (name, state, locked) = case
            val controller: GroupCallController = mock {
                on { this.state } doReturn MutableStateFlow(state)
                on { video } doReturn pictures
            }
            val auth: AuthenticationStateManager = mock { on { isLocked } doReturn MutableStateFlow(locked) }
            val viewModel = GroupCallViewModel({ controller }, mock(), auth, mock { on { observeOwn() } doReturn flowOf(null) })
            ComposeSemanticsHost { MyApplicationTheme { GroupCallRoot(viewModel, null, onClose = {}) } }.use { host ->
                assertEquals(name, staysOn, host.keepsScreenOn)
            }
        }
    }

    @Test
    fun `a call whose sheet was confirmed at its ring is joined without another one`() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.RECORD_AUDIO)
        ShadowDialog.reset()
        val viewModel = GroupCallViewModel({ controller }, mock(), auth, mock())
        ComposeSemanticsHost { MyApplicationTheme { GroupCallRoot(viewModel, GroupCallJoin("asked", GroupCallOrigin.RING, confirmed = true), onClose = {}) } }.use { host ->
            host.settle()

            assertNull(ShadowDialog.getLatestDialog())
            assertEquals(listOf("asked" to true), joined)
        }
    }

    @Test
    fun `a second join takes the place of the one whose sheet is open`() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val viewModel = GroupCallViewModel({ controller }, mock(), auth, mock())
        var join by mutableStateOf(GroupCallJoin("asked", GroupCallOrigin.STRIP))
        ComposeSemanticsHost { MyApplicationTheme { GroupCallRoot(viewModel, join, onClose = {}) } }.use { host ->
            host.settle()
            assertTrue(ShadowDialog.getLatestDialog().isShowing)

            join = GroupCallJoin("direct", GroupCallOrigin.STRIP)
            host.settle()

            assertFalse(ShadowDialog.getLatestDialog().isShowing)
            assertEquals(listOf("direct" to false), joined)
        }
    }
}
