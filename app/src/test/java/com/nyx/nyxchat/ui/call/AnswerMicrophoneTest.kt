package com.nyx.nyxchat.ui.call

import android.Manifest
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import com.nyx.nyxchat.R
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.call.CallController
import com.nyx.nyxchat.domain.call.CallEvent
import com.nyx.nyxchat.domain.call.CallIds
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.FakePermissionDialog
import com.nyx.nyxchat.ui.inapp.InAppNotifier
import com.nyx.nyxchat.ui.inapp.LocalInAppNotifier
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What answering a named ring does with the system's reply about the microphone. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class AnswerMicrophoneTest {

    @Test
    fun `only a granted microphone answers, and a refusal says so and leads to the settings`() {
        val microphone = Manifest.permission.RECORD_AUDIO
        val cases = listOf(
            // the system's reply, what is sent, the notice, its button
            Case(mapOf(microphone to true), CallEvent.Accept(CallMedia.AUDIO, warned = false, CallIds.LOW_ID), null, null),
            // Refused for good: the system no longer asks
            Case(mapOf(microphone to false), null, R.string.call_permission_microphone, R.string.call_screen_permission_open),
            // Interrupted: it can be asked again
            Case(emptyMap(), null, R.string.call_permission_microphone, null),
        )
        for (case in cases) {
            val events = mutableListOf<CallEvent>()
            val controller: CallController = mock {
                onBlocking { handle(any()) } doAnswer { events.add(it.getArgument(0)) }
            }
            val notifier = InAppNotifier()
            val viewModel = CallViewModel({ controller }, mock())
            ComposeSemanticsHost {
                FakePermissionDialog(case.reply).Provide {
                    CompositionLocalProvider(LocalInAppNotifier provides notifier) {
                        MyApplicationTheme { AcceptActions(CallIds.LOW_ID, video = false, warns = false, viewModel, reducedMotion = true) }
                    }
                }
            }.use { host ->
                host.nodes().firstNotNullOf { it.config.getOrNull(SemanticsActions.CustomActions) }.first().action()
                host.settle()

                val notice = notifier.takeEarly()
                assertEquals("${case.reply}", listOfNotNull(case.sent), events)
                assertEquals("${case.reply}", case.notice, notice?.title?.res)
                assertEquals("${case.reply}", case.button, notice?.action?.labelRes)
            }
        }
    }

    private class Case(val reply: Map<String, Boolean>, val sent: CallEvent?, val notice: Int?, val button: Int?)
}
