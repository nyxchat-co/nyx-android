package com.nyx.nyxchat.ui.gcall

import android.Manifest
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.gcall.GroupCall
import com.nyx.nyxchat.domain.gcall.GroupCallController
import com.nyx.nyxchat.domain.gcall.GroupCallJoin
import com.nyx.nyxchat.domain.gcall.GroupCallMedia
import com.nyx.nyxchat.domain.gcall.GroupCallOrigin
import com.nyx.nyxchat.domain.gcall.GroupCallState
import com.nyx.nyxchat.domain.gcall.GroupCallStatus
import com.nyx.nyxchat.ui.ComposeSemanticsHost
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
