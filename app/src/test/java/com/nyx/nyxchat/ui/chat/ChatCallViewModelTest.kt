package com.nyx.nyxchat.ui.chat

import com.nyx.nyxchat.domain.call.CallController
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.usecase.ObserveConversationCallsUseCase
import com.nyx.nyxchat.domain.conversation.usecase.SetConversationBlockedUseCase
import com.nyx.nyxchat.domain.pay.PaywallGate
import com.nyx.nyxchat.domain.tor.FakeMediatorRouteRepository
import com.nyx.nyxchat.domain.tor.usecase.ObserveTorForAllUseCase
import com.nyx.nyxchat.domain.whistle.MailboxDids
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

@OptIn(ExperimentalCoroutinesApi::class)
class ChatCallViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(UnconfinedTestDispatcher())

    private val listed = MutableStateFlow(false)
    private val controller: CallController = mock {
        on { available } doReturn listed
    }
    private val mailboxDids: MailboxDids = mock()

    private fun viewModel() = ChatCallViewModel(
        controller = dagger.Lazy { controller },
        observeTorForAll = ObserveTorForAllUseCase(FakeMediatorRouteRepository()),
        setBlocked = SetConversationBlockedUseCase(mock(), mock()),
        observeCalls = ObserveConversationCallsUseCase(mock()),
        mailboxDids = mailboxDids,
        paywall = PaywallGate.Open,
    )

    @Test
    fun `the entry follows callable, mailbox, listed and Tor, and a call at a level that uses Tor is offered behind the warning`() {
        data class Case(val callable: Boolean, val mailbox: Boolean, val listed: Boolean, val tor: Boolean, val entry: ChatCallEntry)
        val viewModel = viewModel()
        listOf(
            Case(callable = false, mailbox = true, listed = true, tor = true, entry = ChatCallEntry.Hidden),
            Case(callable = false, mailbox = false, listed = true, tor = false, entry = ChatCallEntry.Hidden),
            Case(callable = true, mailbox = true, listed = false, tor = false, entry = ChatCallEntry.Warned),
            Case(callable = true, mailbox = true, listed = true, tor = true, entry = ChatCallEntry.Warned),
            Case(callable = true, mailbox = false, listed = false, tor = true, entry = ChatCallEntry.Hidden),
            Case(callable = true, mailbox = false, listed = false, tor = false, entry = ChatCallEntry.Hidden),
            Case(callable = true, mailbox = false, listed = true, tor = true, entry = ChatCallEntry.Warned),
            Case(callable = true, mailbox = false, listed = true, tor = false, entry = ChatCallEntry.Ready),
        ).forEach { case ->
            assertEquals("$case", case.entry, viewModel.entry(case.callable, case.listed, case.tor, case.mailbox))
        }
        assertTrue(ChatCallEntry.Warned.isCallable())
    }

    @Test
    fun `the mailbox test asks the registry for our did of the chat`() = runTest {
        whenever(mailboxDids.isMailbox("did:peer:2.Ez6LSbox")).thenReturn(true)
        whenever(mailboxDids.isMailbox("did:peer:2.Ez6LSmain")).thenReturn(false)
        val viewModel = viewModel()

        assertTrue(viewModel.isMailbox("did:peer:2.Ez6LSbox"))
        assertFalse(viewModel.isMailbox("did:peer:2.Ez6LSmain"))
        assertFalse(viewModel.isMailbox(null))
    }

    @Test
    fun `a call with Tor off starts at once`() = runTest {
        whenever(controller.start(any(), any(), any())).thenReturn(true)
        var started = false

        viewModel().start("chat", CallMedia.AUDIO, warned = false) { started = true }

        assertTrue(started)
    }

    @Test
    fun `a call the controller refuses runs the failure callback and not the started one`() = runTest {
        whenever(controller.start(any(), any(), any())).thenReturn(false)
        var started = false
        var failed = false

        viewModel().start("chat", CallMedia.AUDIO, warned = false, onFailed = { failed = true }) { started = true }

        assertTrue(failed)
        assertFalse(started)
    }
}
