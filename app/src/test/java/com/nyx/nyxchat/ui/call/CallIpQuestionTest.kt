package com.nyx.nyxchat.ui.call

import android.app.Dialog
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.call.CallController
import com.nyx.nyxchat.domain.call.CallControls
import com.nyx.nyxchat.domain.call.CallEvent
import com.nyx.nyxchat.domain.call.CallVideo
import com.nyx.nyxchat.domain.call.model.CallPhase
import com.nyx.nyxchat.domain.call.model.CallState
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
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/** The IP warning an answered push ring shows while its call is fetched. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class CallIpQuestionTest {

    @Test
    fun `the sheet confirms or declines the answer, goes with the question, and leaves the screen connecting until the window closes`() {
        for ((button, event) in listOf("Answer anyway" to CallEvent.AddressConfirmed, "Cancel" to CallEvent.Decline)) {
            val events = mutableListOf<CallEvent>()
            val call = MutableStateFlow(CallState(CallPhase.FETCHING, asksAddress = true))
            val pictures: CallVideo = mock {
                on { remoteVideoLive } doReturn MutableStateFlow(false)
                on { localVideo } doReturn MutableStateFlow(false)
            }
            val controller: CallController = mock {
                on { state } doReturn call
                on { controls } doReturn MutableStateFlow(CallControls())
                on { video } doReturn pictures
                onBlocking { handle(any()) } doAnswer { events.add(it.getArgument(0)) }
            }
            var closed = false
            val viewModel = CallViewModel({ controller }, mock())
            ComposeSemanticsHost { MyApplicationTheme { CallRoot(viewModel, onClose = { closed = true }) } }.use { host ->
                val sheet = ShadowDialog.getLatestDialog()
                assertTrue(sheet.isShowing)

                sheet.click(button)
                host.settle()
                assertEquals(listOf(event), events)

                call.value = CallState(CallPhase.FETCHING)
                host.settle()
                assertFalse(sheet.isShowing)
                assertTrue(host.hasText("Connecting…"))

                // A group call took the ring and opens its own window
                call.value = CallState(CallPhase.IDLE)
                host.settle()
                assertTrue(closed)
                assertTrue(host.hasText("Connecting…"))
            }
        }
    }
}

/** Taps the button [label] of a sheet, which is a window of its own. */
internal fun Dialog.click(label: String) {
    fun views(view: View): List<View> = listOf(view) + ((view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { views(group.getChildAt(it)) } }.orEmpty())
    fun nodes(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::nodes)
    val root = views(window!!.decorView).filterIsInstance<RootForTest>().single().semanticsOwner.rootSemanticsNode
    nodes(root).single { node -> node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true }.config[SemanticsActions.OnClick].action!!()
}
