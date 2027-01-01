package com.nyx.nyxchat.ui.window

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.runComposeUiTest
import androidx.lifecycle.SavedStateHandle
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
import com.nyx.nyxchat.domain.chat.usecase.GetConversationByIdUseCase
import com.nyx.nyxchat.domain.devices.ObserveChatSetupUseCase
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.pay.PaywallGate
import com.nyx.nyxchat.domain.tor.usecase.ObserveTorForAllUseCase
import com.nyx.nyxchat.ui.calls.CallInfoViewModel
import com.nyx.nyxchat.ui.calls.CallsViewModel
import com.nyx.nyxchat.ui.chat.ChatCallViewModel
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verifyBlocking
import java.text.DateFormat
import java.time.LocalDate
import java.time.ZoneId
import java.util.Date

@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
class CallPanesTest {

    private val today = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val log = MutableStateFlow(emptyList<CallLogRow>())
    private val deleted = mutableListOf<List<String>>()
    private var cleared = 0
    private val opened = mutableListOf<String>()
    private var gone = 0

    private val repository = object : CallLogRepository {
        override fun observeAll() = log

        override fun observeFor(conversationId: String) = flowOf(rowsOfHidden + log.value).map { rows -> rows.filter { it.conversationId == conversationId } }

        override suspend fun delete(callIds: List<String>) {
            deleted += callIds
        }

        override suspend fun deleteFor(conversationId: String) = Unit

        override suspend fun clear() {
            cleared++
        }
    }

    /** Calls the database keeps for a chat the log does not list. */
    private var rowsOfHidden = emptyList<CallLogRow>()

    private val tor = MutableStateFlow(false)
    private val controller: CallController = mock {
        on { available } doReturn MutableStateFlow(true)
        on { state } doReturn MutableStateFlow(CallState())
        // Each reason to ask on its own: the entry says so where Tor is on, the controller where it is off
        onBlocking { needsWarning(any()) } doAnswer { !tor.value }
    }

    private val callViewModel by lazy {
        ChatCallViewModel(
            controller = { controller },
            observeTorForAll = mock<ObserveTorForAllUseCase> { on { invoke() } doReturn tor },
            setBlocked = mock(),
            observeCalls = ObserveConversationCallsUseCase(repository),
            mailboxDids = mock(),
            paywall = PaywallGate.Open,
        )
    }

    private val callsViewModel by lazy { CallsViewModel(ObserveCallLogUseCase(repository), DeleteCallsUseCase(repository)) }

    @Before
    fun mainRunsInline() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun mainRestored() = Dispatchers.resetMain()

    private fun call(
        id: String,
        chat: String,
        name: String,
        at: Long = today + 60_000,
        direction: CallDirection = CallDirection.INCOMING,
        media: CallMedia = CallMedia.AUDIO,
        outcome: CallOutcome = CallOutcome.ANSWERED,
        durationMs: Long? = null,
        canCall: Boolean = true,
    ) = CallLogRow(id, chat, name, direction, media, outcome, at, durationMs, canCall)

    private fun time(at: Long) = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(at))

    private fun list(body: ComposeUiTest.() -> Unit) = runComposeUiTest {
        setContent {
            MyApplicationTheme {
                WindowModals {
                    WindowMenuHost(remember { WindowMenuState() }) {
                        CallListPane(null, callsViewModel, callViewModel, onOpen = { opened += it })
                    }
                }
            }
        }
        waitForIdle()
        body()
    }

    private fun page(chat: String, contact: Conversation = contact(chat), body: ComposeUiTest.() -> Unit) = runComposeUiTest {
        val viewModel = CallInfoViewModel(
            SavedStateHandle(mapOf(CallInfoViewModel.ARG_CONVERSATION_ID to chat)),
            ObserveConversationCallsUseCase(repository),
            mock<GetConversationByIdUseCase> { onBlocking { invoke(chat) } doReturn flowOf(contact) },
            DeleteCallsUseCase(repository),
            ObserveChatSetupUseCase { flowOf(null) },
        )
        setContent {
            MyApplicationTheme {
                WindowModals {
                    var shown by remember { mutableStateOf(true) }
                    if (shown) {
                        CallInfoPane(viewModel, callsViewModel, callViewModel, onChat = { opened += it }, onGone = {
                            gone++
                            shown = false
                        }, onBack = null)
                    }
                }
            }
        }
        waitForIdle()
        body()
    }

    private fun contact(id: String, blocked: Boolean = false) = Conversation(
        id = id,
        name = "Lena",
        participants = listOf(Participant("did:lena", "Lena", null, ParticipantRole.MEMBER, joinedAt = 0, isCurrentUser = false)),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 0,
        updatedAt = 0,
        type = ConversationType.DIRECT,
        status = ConversationStatus.ACTIVE,
        avatarUrl = null,
        blocked = blocked,
    )

    @Test
    fun `calls are listed by day with how each went, and a row opens the calls of its contact`() {
        val missedAt = today - 3_600_000
        log.value = listOf(
            call("a", "daniel", "Daniel"),
            call("b", "lena", "Lena", at = missedAt, outcome = CallOutcome.MISSED),
        )

        list {
            onNodeWithText("Today").assertExists()
            onNodeWithText("Yesterday").assertExists()
            onNodeWithText("Incoming, ${time(today + 60_000)}", useUnmergedTree = true).assertExists()
            onNodeWithText("Missed call, ${time(missedAt)}", useUnmergedTree = true).assertExists()

            onNodeWithText("Lena").performClick()

            assertEquals(listOf("lena"), opened)
        }
    }

    @Test
    fun `calling back with the row's medium asks about the IP address before anything is sent`() {
        listOf(CallMedia.AUDIO to "Voice call", CallMedia.VIDEO to "Video call").forEach { (media, button) ->
            listOf(false, true).forEach { usesTor ->
                tor.value = usesTor
                log.value = listOf(call("a", "daniel", "Daniel", media = media))
                list {
                    onNodeWithContentDescription(button).performClick()
                    waitForIdle()

                    onNodeWithText("Call anyway").assertExists()
                    assertEquals(emptyList<String>(), opened)
                }
            }
        }
        verifyBlocking(controller, never()) { start(any(), any(), anyOrNull()) }
    }

    @Test
    fun `a contact who cannot be called has no button to call back`() {
        log.value = listOf(call("a", "daniel", "Daniel", canCall = false))

        list { assertEquals(0, onAllNodesWithContentDescription("Voice call").fetchSemanticsNodes().size) }
    }

    @Test
    fun `the secondary button deletes that call alone, once confirmed`() {
        log.value = listOf(call("a", "daniel", "Daniel"), call("b", "lena", "Lena"))

        list {
            onNodeWithText("Lena").performMouseInput { rightClick() }
            waitForIdle()
            onNodeWithText("Delete").performClick()
            waitForIdle()
            onNodeWithText("Cancel").performClick()
            waitForIdle()
            assertFalse(callsViewModel.uiState.value.selection.isSelecting)
            assertEquals(emptyList<List<String>>(), deleted)

            onNodeWithText("Lena").performMouseInput { rightClick() }
            waitForIdle()
            onNodeWithText("Delete").performClick()
            waitForIdle()
            onNodeWithText("Delete").performClick()
            waitForIdle()

            assertEquals(listOf(listOf("b")), deleted)
        }
    }

    @Test
    fun `More clears the call log, once confirmed`() {
        log.value = listOf(call("a", "daniel", "Daniel"))

        list {
            onNodeWithContentDescription("More options").performClick()
            waitForIdle()
            onNodeWithText("Clear call log").performClick()
            waitForIdle()
            assertEquals(0, cleared)
            onNodeWithText("Delete").performClick()
            waitForIdle()

            assertEquals(1, cleared)
        }
    }

    @Test
    fun `an empty log says so and offers nothing to clear`() = list {
        onNodeWithText("No calls yet").assertExists()
        assertEquals(0, onAllNodesWithContentDescription("More options").fetchSemanticsNodes().size)
    }

    @Test
    fun `a contact's page shows each day with how long the calls were, and leads to the chat`() {
        log.value = listOf(
            call("a", "lena", "Lena", direction = CallDirection.OUTGOING, media = CallMedia.VIDEO, durationMs = 31 * 60_000L + 5_000),
            call("b", "lena", "Lena", at = today - 3_600_000, durationMs = 45_000),
        )

        page("lena") {
            listOf("Lena", "Today", "Yesterday").forEach { onNodeWithText(it).assertExists() }
            listOf("Outgoing video call", "31 min", "Incoming", "45 sec").forEach { onNodeWithText(it, useUnmergedTree = true).assertExists() }

            onNodeWithText("Chat").performClick()

            assertEquals(listOf("lena"), opened)
            assertEquals(0, gone)
        }
    }

    @Test
    fun `a chat the log does not list has no page, and one that leaves the log closes it`() {
        rowsOfHidden = listOf(call("secret", "hidden", "Lena"))
        log.value = listOf(call("a", "lena", "Lena"))

        page("hidden") {
            assertEquals(0, onAllNodesWithText("Lena").fetchSemanticsNodes().size)
            assertEquals(1, gone)
        }
        page("lena") {
            onNodeWithText("Lena").assertExists()

            log.value = emptyList()
            waitForIdle()

            assertEquals(2, gone)
        }
    }

    @Test
    fun `the calls of a contact's page ask first too, and are off for a blocked contact`() {
        tor.value = true
        log.value = listOf(call("a", "lena", "Lena"))

        page("lena") {
            onNodeWithText("Voice call").performClick()
            waitForIdle()

            onNodeWithText("Call anyway").assertExists()
        }
        page("lena", contact("lena", blocked = true)) {
            onNodeWithText("Voice call").assertIsNotEnabled()
            onNodeWithText("Video call").assertIsNotEnabled()
        }
        verifyBlocking(controller, never()) { start(any(), any(), anyOrNull()) }
    }
}
