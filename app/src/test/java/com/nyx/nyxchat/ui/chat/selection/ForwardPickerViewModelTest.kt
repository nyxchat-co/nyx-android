package com.nyx.nyxchat.ui.chat.selection

import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.chat.ForwardRules
import com.nyx.nyxchat.domain.chat.usecase.ForwardMessagesUseCase
import com.nyx.nyxchat.domain.chat.usecase.ForwardParams
import com.nyx.nyxchat.domain.chat.usecase.ForwardResult
import com.nyx.nyxchat.domain.chats.usecase.GetConversationsUseCase
import com.nyx.nyxchat.domain.conversation.usecase.OpenNoteToSelfUseCase
import com.nyx.nyxchat.domain.devices.ChatSetups
import com.nyx.nyxchat.domain.devices.ObserveChatSetupUseCase
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.ui.selection.ConversationSelection
import com.nyx.nyxchat.ui.selection.ConversationSelectionFactory
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/** The forward picker: which chats it lists, how search and recents divide them, what is picked, and what a refusal does. */
@OptIn(ExperimentalCoroutinesApi::class)
class ForwardPickerViewModelTest {

    @get:Rule
    val main = MainDispatcherRule()

    private val conversations: GetConversationsUseCase = mock()
    private val forward: ForwardMessagesUseCase = mock()
    private val openNote: OpenNoteToSelfUseCase = mock()
    private val selection: ConversationSelection = mock()
    private val selectionFactory: ConversationSelectionFactory = mock()

    private fun chat(id: String, name: String, updatedAt: Long, type: ConversationType = ConversationType.DIRECT, status: ConversationStatus = ConversationStatus.ACTIVE) = Conversation(
        id = id,
        name = name,
        participants = listOf(
            Participant("did:key:z$id", name, null, ParticipantRole.MEMBER, 0L, isCurrentUser = false),
            Participant("did:key:zme", "Me", null, ParticipantRole.MEMBER, 0L, isCurrentUser = true),
        ),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 0,
        updatedAt = updatedAt,
        type = type,
        status = status,
        avatarUrl = null,
    )

    /** The chats this device cannot write in yet. */
    private var notReady = emptySet<String>()

    private fun viewModel(vararg chats: Conversation): ForwardPickerViewModel {
        runBlocking { whenever(conversations()).thenReturn(flowOf(chats.toList())) }
        whenever(selectionFactory.create(any(), any())).thenReturn(selection)
        val setups = object : ChatSetups {
            override fun observe(conversationId: String) = flowOf(null)
            override fun observeNotReady() = flowOf(notReady)
        }
        return ForwardPickerViewModel(conversations, forward, openNote, selectionFactory, ObserveChatSetupUseCase(setups)).also { main.testDispatcher.scheduler.advanceUntilIdle() }
    }

    @Test
    fun `should list only the chats that take a forward, most recent first`() {
        val vm = viewModel(
            chat("old", "Old", 1),
            chat("new", "New", 9),
            chat("whistle", "Org", 5, ConversationType.WHISTLE),
            chat("closed", "Closed", 6, status = ConversationStatus.CLOSED),
            chat("group", "Group", 7, ConversationType.GROUP),
        )

        assertEquals(listOf("new", "group", "old"), vm.state.value.candidates.map { it.id })
    }

    @Test
    fun `should offer no chat that this device cannot write in yet`() {
        notReady = setOf("waits")

        val vm = viewModel(chat("ready", "Ready", 1), chat("waits", "Waits", 2))

        assertEquals(listOf("ready"), vm.state.value.candidates.map { it.id })
    }

    @Test
    fun `should split recent from the rest by name, and search over all of them`() {
        val vm = viewModel(*(1..6).map { chat("c$it", "Chat-$it", it.toLong()) }.toTypedArray())

        val idle = vm.state.value.sections
        assertEquals(ForwardPickerState.RECENT_COUNT, idle.recent.size)
        assertEquals(listOf("c6", "c5", "c4", "c3"), idle.recent.map { it.id })
        assertEquals(listOf("c1", "c2"), idle.others.map { it.id })
        assertFalse(idle.searching)

        vm.onQueryChange("CHAT-5")
        val found = vm.state.value.sections
        assertTrue(found.searching)
        assertTrue(found.recent.isEmpty())
        assertEquals(listOf("c5"), found.others.map { it.id })
    }

    @Test
    fun `should list the note to self first, as a stand-in before it exists, and match it by title`() {
        val vm = viewModel(chat("a", "Family", 1))
        vm.onNoteTitleChange("Note to self")

        assertEquals(Conversation.NOTE_TO_SELF_STAND_IN_ID, vm.state.value.sections.note?.id)
        vm.onQueryChange("note")
        assertTrue(vm.state.value.sections.note != null)
        vm.onQueryChange("family")
        assertNull(vm.state.value.sections.note)
    }

    @Test
    fun `should create the note when its stand-in is picked`() = runTest {
        val vm = viewModel(chat("a", "A", 1))
        whenever(forward.invoke(any())).thenReturn(ForwardResult(targets = 1, refusedTargets = 0))
        whenever(openNote.invoke()).thenReturn(Conversation.noteToSelf("note-1"))
        vm.toggle(Conversation.NOTE_TO_SELF_STAND_IN_ID)

        vm.send("source", listOf("m1")) { }
        main.testDispatcher.scheduler.advanceUntilIdle()

        val captor = argumentCaptor<ForwardParams>()
        verify(forward).invoke(captor.capture())
        assertEquals(listOf("note-1"), captor.firstValue.targetConversationIds)
    }

    @Test
    fun `should ask the secret code for a hidden note and send only once it was right`() = runTest {
        val vm = viewModel(chat("a", "A", 1))
        whenever(forward.invoke(any())).thenReturn(ForwardResult(targets = 1, refusedTargets = 0))
        whenever(openNote.invoke()).thenReturn(Conversation.noteToSelf("note-1").copy(isHidden = true))
        vm.toggle(Conversation.NOTE_TO_SELF_STAND_IN_ID)

        vm.send("source", listOf("m1")) { }
        main.testDispatcher.scheduler.advanceUntilIdle()

        verify(forward, never()).invoke(any())
        assertFalse(vm.state.value.sending)
        val onRight = argumentCaptor<() -> Unit>()
        verify(selection).askCode(onRight.capture())

        onRight.firstValue()
        main.testDispatcher.scheduler.advanceUntilIdle()

        val sent = argumentCaptor<ForwardParams>()
        verify(forward).invoke(sent.capture())
        assertEquals(listOf("note-1"), sent.firstValue.targetConversationIds)
    }

    @Test
    fun `should pick and unpick a chat, up to the most a forward goes to`() {
        val vm = viewModel(*(1..ForwardRules.MAX_TARGETS + 2).map { chat("c$it", "Chat $it", it.toLong()) }.toTypedArray())

        (1..ForwardRules.MAX_TARGETS + 2).forEach { vm.toggle("c$it") }
        assertEquals(ForwardRules.MAX_TARGETS, vm.state.value.selectedIds.size)
        assertTrue(vm.state.value.atLimit)

        vm.toggle("c1")
        assertEquals(ForwardRules.MAX_TARGETS - 1, vm.state.value.selectedIds.size)
    }

    @Test
    fun `should not send with no chat picked`() = runTest {
        val vm = viewModel(chat("a", "A", 1))

        vm.send("source", listOf("m1")) { error("not sent") }
        main.testDispatcher.scheduler.advanceUntilIdle()

        verify(forward, never()).invoke(any())
    }

    @Test
    fun `should send the picked chats and the comment, and report how many`() = runTest {
        val vm = viewModel(chat("a", "A", 1), chat("b", "B", 2))
        whenever(forward.invoke(any())).thenReturn(ForwardResult(targets = 2, refusedTargets = 0))
        vm.toggle("a")
        vm.toggle("b")
        vm.onCommentChange("see this")

        var sent = -1
        vm.send("source", listOf("m1", "m2")) { sent = it }
        main.testDispatcher.scheduler.advanceUntilIdle()

        val captor = argumentCaptor<ForwardParams>()
        verify(forward).invoke(captor.capture())
        assertEquals("source", captor.firstValue.sourceConversationId)
        assertEquals(listOf("m1", "m2"), captor.firstValue.messageIds)
        assertEquals(listOf("a", "b"), captor.firstValue.targetConversationIds)
        assertEquals("see this", captor.firstValue.comment)
        assertEquals(2, sent)
        assertFalse(vm.state.value.sending)
    }

    @Test
    fun `should stay open and say why when the forward is refused`() = runTest {
        val vm = viewModel(chat("a", "A", 1))
        vm.toggle("a")

        mapOf(
            ForwardMessagesUseCase.FIELD_TARGETS to R.string.forward_refused_targets,
            ForwardMessagesUseCase.FIELD_ITEMS to R.string.forward_refused_not_here,
            ForwardMessagesUseCase.FIELD_MESSAGES to R.string.forward_refused,
        ).forEach { (field, text) ->
            whenever(forward.invoke(any())).thenAnswer { throw AppError.ValidationError(message = "none", field = field) }

            vm.send("source", listOf("m1")) { error("not sent") }
            main.testDispatcher.scheduler.advanceUntilIdle()

            assertEquals(text, vm.state.value.errorRes)
            assertFalse(vm.state.value.sending)
        }
    }

    @Test
    fun `should start each opening from nothing picked`() {
        val vm = viewModel(chat("a", "A", 1))
        vm.toggle("a")
        vm.onQueryChange("x")
        vm.onCommentChange("hello")

        vm.reset()

        val state = vm.state.value
        assertTrue(state.selectedIds.isEmpty())
        assertEquals("", state.query)
        assertEquals("", state.comment)
        assertNull(state.errorRes)
    }

    @Test
    fun `should keep the comment and the picked ids out of its text`() {
        val vm = viewModel(chat("a", "A", 1))
        vm.toggle("a")
        vm.onCommentChange("private words")

        assertFalse(vm.state.value.toString().contains("private words"))
    }
}
