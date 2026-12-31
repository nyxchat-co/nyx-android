package com.nyx.nyxchat.ui.calls

import android.Manifest
import android.app.Application
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.test.core.app.ApplicationProvider
import com.nyx.nyxchat.R
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.call.CallController
import com.nyx.nyxchat.domain.call.CallLogRepository
import com.nyx.nyxchat.domain.call.CallLogRow
import com.nyx.nyxchat.domain.call.model.CallDirection
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallOutcome
import com.nyx.nyxchat.domain.call.model.CallState
import com.nyx.nyxchat.domain.call.usecase.DeleteCallsUseCase
import com.nyx.nyxchat.domain.call.usecase.ObserveCallLogUseCase
import com.nyx.nyxchat.domain.call.usecase.ObserveConversationCallsUseCase
import com.nyx.nyxchat.domain.conversation.usecase.SetConversationBlockedUseCase
import com.nyx.nyxchat.domain.pay.PaywallGate
import com.nyx.nyxchat.domain.tor.FakeMediatorRouteRepository
import com.nyx.nyxchat.domain.tor.usecase.ObserveTorForAllUseCase
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.chat.ChatCallViewModel
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.verifyBlocking
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A row of the call log offers a call and a video call, whatever the logged call was. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class, qualifiers = "w320dp-h640dp-mdpi")
class CallLogButtonsTest {

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val voice = context.getString(R.string.call_voice_call)
    private val video = context.getString(R.string.call_video_call)

    private val controller = mock<CallController> {
        on { available } doReturn MutableStateFlow(true)
        on { state } doReturn MutableStateFlow(CallState())
        onBlocking { needsWarning(any()) } doReturn false
        onBlocking { start(any(), any(), any()) } doReturn true
    }

    @Before
    fun setUp() {
        shadowOf(context).grantPermissions(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA, Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun row(id: String, media: CallMedia, canCall: Boolean = true) = CallLogRow(id, "chat-$id", "A caller with a long name $id", CallDirection.INCOMING, media, CallOutcome.MISSED, 1L, null, canCall)

    private fun screen(vararg rows: CallLogRow): Pair<CallsViewModel, ComposeSemanticsHost> {
        val repository = mock<CallLogRepository> { on { observeAll() } doReturn MutableStateFlow(rows.toList()) }
        val viewModel = CallsViewModel(ObserveCallLogUseCase(repository), DeleteCallsUseCase(repository))
        val calls = ChatCallViewModel(
            controller = dagger.Lazy { controller },
            observeTorForAll = ObserveTorForAllUseCase(FakeMediatorRouteRepository()),
            setBlocked = SetConversationBlockedUseCase(mock(), mock()),
            observeCalls = ObserveConversationCallsUseCase(mock()),
            mailboxDids = mock(),
            paywall = PaywallGate.Open,
        )
        return viewModel to ComposeSemanticsHost { MyApplicationTheme { CallsScreen(viewModel = viewModel, callViewModel = calls) } }
    }

    private fun ComposeSemanticsHost.buttons(label: String): List<SemanticsNode> = nodes().filter { node -> node.config.getOrNull(SemanticsProperties.ContentDescription)?.contains(label) == true }

    @Test
    fun `each row has a handset and then a camera, and each starts its own kind of call`() {
        val (_, host) = screen(row("1", CallMedia.VIDEO))
        host.use {
            val handset = it.nodeWithContentDescription(voice)
            val camera = it.nodeWithContentDescription(video)
            assertTrue("the handset comes first", handset.boundsInRoot.right <= camera.boundsInRoot.left)

            it.click(handset)
            verifyBlocking(controller) { start("chat-1", CallMedia.AUDIO, false) }
            it.click(camera)
            verifyBlocking(controller) { start("chat-1", CallMedia.VIDEO, false) }
        }
    }

    @Test
    fun `both buttons keep their 48dp beside the name on a narrow phone with large text`() {
        RuntimeEnvironment.setFontScale(2f)
        val (_, host) = screen(row("1", CallMedia.AUDIO))
        host.use {
            val handset = it.nodeWithContentDescription(voice).boundsInRoot
            val camera = it.nodeWithContentDescription(video).boundsInRoot
            // Where the text column starts; the JVM measures no real glyphs, so its room is what the buttons leave of the row
            val textStart = it.unmergedNodeWithText("A caller with a long name 1").boundsInRoot.left

            assertEquals(48f, handset.width, 0.5f)
            assertEquals(48f, camera.width, 0.5f)
            assertTrue("the name and its line keep room: ${handset.left - textStart}dp", handset.left - textStart >= 140f)
            assertTrue("the camera is on the screen", camera.right <= 320f)
        }
    }

    @Test
    fun `a row whose chat cannot be called, and every row while selecting, has neither`() {
        val (viewModel, host) = screen(row("1", CallMedia.AUDIO), row("2", CallMedia.AUDIO, canCall = false))
        host.use {
            assertEquals(1, it.buttons(voice).size)
            assertEquals(1, it.buttons(video).size)

            viewModel.onToggle("2")
            it.settle()

            assertEquals(0, it.buttons(voice).size + it.buttons(video).size)
        }
    }
}
