package com.nyx.nyxchat.ui.chat.reactions

import androidx.lifecycle.SavedStateHandle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.chat.ReactionOutcome
import com.nyx.nyxchat.domain.chat.ReactionUsage
import com.nyx.nyxchat.domain.chat.usecase.ObserveReactionsUseCase
import com.nyx.nyxchat.domain.chat.usecase.ReactToMessageUseCase
import com.nyx.nyxchat.domain.model.MessageReaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@OptIn(ExperimentalCoroutinesApi::class)
class MessageReactionsViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private val observe: ObserveReactionsUseCase = mock()
    private val react: ReactToMessageUseCase = mock()
    private val usage: ReactionUsage = mock()
    private val held = MutableStateFlow(listOf(MessageReaction("m", "did:a", "👍", 1)))

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        whenever(observe("chat")).thenReturn(held)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel(chat: String = "chat") = MessageReactionsViewModel(observe, react, usage, SavedStateHandle(mapOf("conversationId" to chat)))

    @Test
    fun `should hand the screen the reactions of its chat`() = runTest(dispatcher) {
        val vm = viewModel()
        val job = backgroundScopeCollect(vm)
        runCurrent()

        assertEquals(listOf("did:a"), vm.reactions.value.map { it.reactorDid })
        job.cancel()
    }

    private fun kotlinx.coroutines.test.TestScope.backgroundScopeCollect(vm: MessageReactionsViewModel) = backgroundScope.launch { vm.reactions.collect { } }

    @Test
    fun `should have no reactions without a chat id`() = runTest(dispatcher) {
        val vm = viewModel(chat = "")
        runCurrent()

        assertEquals(emptyList<MessageReaction>(), vm.reactions.value)
    }

    @Test
    fun `should pass a tap to the use case and say nothing when it was taken`() = runTest(dispatcher) {
        whenever(react("m", "x")).thenReturn(ReactionOutcome.SET)
        val vm = viewModel()
        val notices = mutableListOf<Int>()
        val job = backgroundScope.launch { vm.notices.collect { notices += it } }
        runCurrent()

        vm.react("m", "x")
        runCurrent()

        verify(react).invoke("m", "x")
        assertEquals(emptyList<Int>(), notices)
        job.cancel()
    }

    @Test
    fun `should tell the user when the message stopped taking reactions`() = runTest(dispatcher) {
        whenever(react("m", "x")).thenReturn(ReactionOutcome.REFUSED)
        val vm = viewModel()
        val notices = mutableListOf<Int>()
        val job = backgroundScope.launch { vm.notices.collect { notices += it } }
        runCurrent()

        vm.react("m", "x")
        runCurrent()

        assertEquals(listOf(R.string.message_react_refused), notices)
        job.cancel()
    }

    @Test
    fun `should tell the user when the write failed`() = runTest(dispatcher) {
        org.mockito.kotlin.doThrow(IllegalStateException("db")).whenever(react).invoke("m", "x")
        val vm = viewModel()
        val notices = mutableListOf<Int>()
        val job = backgroundScope.launch { vm.notices.collect { notices += it } }
        runCurrent()

        vm.react("m", "x")
        runCurrent()

        assertEquals(listOf(R.string.message_react_refused), notices)
        job.cancel()
    }

    @Test
    fun `should open and shut the sheet that names who reacted`() = runTest(dispatcher) {
        val vm = viewModel()

        assertNull(vm.reactorsOf.value)
        vm.showReactors("m")
        assertEquals("m", vm.reactorsOf.first())
        vm.dismissReactors()
        assertNull(vm.reactorsOf.value)
    }
}
