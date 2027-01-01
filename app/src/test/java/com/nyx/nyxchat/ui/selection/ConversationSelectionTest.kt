package com.nyx.nyxchat.ui.selection

import android.util.Log
import com.nyx.nyxchat.R
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.domain.conversation.usecase.DeleteConversationUseCase
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationAction
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.GroupAdmin
import com.nyx.nyxchat.domain.model.GroupMember
import com.nyx.nyxchat.domain.model.MuteDuration
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.ui.hidden.SecretCodeError
import com.nyx.nyxchat.ui.security.PinStepUpTestKit
import com.nyx.nyxchat.ui.security.typePin
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/**
 * The multi-select of the chat list, the Whistles list and the hidden list: a long press enters
 * it, a tap toggles, each bulk action reaches the use case with exactly the selected ids and ends
 * the mode, a destructive one asks once for the whole selection, and Hide asks the secret code.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class ConversationSelectionTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val a = selectionConversation("a")
    private val b = selectionConversation("b", type = ConversationType.GROUP)
    private val c = selectionConversation("c")

    private fun TestScope.rig(isCodeSet: Boolean = true, maximum: Boolean = false) = SelectionTestRig(mainDispatcherRule.testDispatcher, isCodeSet, maximum)

    private fun TestScope.selection(rig: SelectionTestRig, inHiddenList: Boolean = false) = rig.factory.create(this, inHiddenList)

    // Entering, toggling and leaving

    @Test
    fun `a long press enters selection mode with that row selected`() = runTest {
        val sel = selection(rig())

        sel.onLongPress(a)

        val state = sel.state.value
        assertTrue(state.isSelecting)
        assertEquals(setOf("a"), state.selectedIds)
        assertEquals(1, state.count)
    }

    @Test
    fun `a tap toggles a row only while selecting, and deselecting the last row leaves the mode`() = runTest {
        val sel = selection(rig())

        assertFalse("outside selection mode a tap is not taken", sel.onRowTap(a))

        sel.onLongPress(a)
        assertTrue(sel.onRowTap(b))
        assertEquals(setOf("a", "b"), sel.state.value.selectedIds)

        assertTrue(sel.onRowTap(a))
        assertTrue(sel.onRowTap(b))
        assertFalse(sel.state.value.isSelecting)
        assertTrue(sel.state.value.selectedIds.isEmpty())
    }

    @Test
    fun `select all selects every row, and exit clears the selection`() = runTest {
        val sel = selection(rig())
        sel.onLongPress(a)

        sel.selectAll(listOf(a, b, c))
        assertEquals(setOf("a", "b", "c"), sel.state.value.selectedIds)

        sel.exit()
        assertFalse(sel.state.value.isSelecting)
        assertTrue(sel.state.value.actions.isEmpty())
    }

    @Test
    fun `a selected row that leaves the list leaves the selection, and the last one ends the mode`() = runTest {
        val sel = selection(rig())
        sel.selectAll(listOf(a, b))

        sel.onRowsChanged(listOf(b, c))
        assertEquals(setOf("b"), sel.state.value.selectedIds)

        sel.onRowsChanged(listOf(c))
        assertFalse(sel.state.value.isSelecting)
    }

    @Test
    fun `a refreshed row replaces the selected copy, so the actions follow its new state`() = runTest {
        val sel = selection(rig())
        sel.onLongPress(a)
        assertTrue(ConversationAction.MUTE in sel.state.value.actions)

        sel.onRowsChanged(listOf(a.copy(mutedUntil = Long.MAX_VALUE)))

        assertTrue(ConversationAction.UNMUTE in sel.state.value.actions)
    }

    @Test
    fun `the state's text carries no conversation id`() = runTest {
        val sel = selection(rig())
        sel.onLongPress(selectionConversation("did:peer:2.Ez6LSsecret"))

        assertFalse(sel.state.value.toString().contains("did:peer"))
    }

    // Bulk actions

    @Test
    fun `pin pins exactly the selected conversations and ends the mode`() = runTest {
        val rig = rig()
        val sel = selection(rig)
        sel.selectAll(listOf(a, b))

        sel.onAction(ConversationAction.PIN)
        advanceUntilIdle()

        verify(rig.change).pin(listOf("a", "b"), true)
        assertFalse(sel.state.value.isSelecting)
    }

    @Test
    fun `unpin unpins when every selected row is pinned`() = runTest {
        val rig = rig()
        val sel = selection(rig)
        sel.selectAll(listOf(a.copy(isPinned = true), b.copy(isPinned = true)))
        assertTrue(ConversationAction.UNPIN in sel.state.value.actions)

        sel.onAction(ConversationAction.UNPIN)
        advanceUntilIdle()

        verify(rig.change).pin(listOf("a", "b"), false)
    }

    @Test
    fun `a mixed selection offers mute, and mute mutes all of it`() = runTest {
        val rig = rig()
        val sel = selection(rig)
        sel.selectAll(listOf(a, b.copy(mutedUntil = Long.MAX_VALUE)))
        assertTrue(ConversationAction.MUTE in sel.state.value.actions)
        assertFalse(ConversationAction.UNMUTE in sel.state.value.actions)

        sel.onAction(ConversationAction.MUTE)
        assertTrue(sel.state.value.askingMute)
        verifyNoInteractions(rig.change)

        val before = System.currentTimeMillis()
        sel.onMuteChosen(MuteDuration.WEEK)
        advanceUntilIdle()

        val mutedUntil = argumentCaptor<Long>()
        verify(rig.change).mute(eq(listOf("a", "b")), mutedUntil.capture())
        assertTrue(mutedUntil.firstValue >= MuteDuration.WEEK.until(before))
        assertFalse(sel.state.value.isSelecting)
    }

    @Test
    fun `dismissing the mute sheet mutes nothing and keeps the selection`() = runTest {
        val rig = rig()
        val sel = selection(rig)
        sel.selectAll(listOf(a, b))
        sel.onAction(ConversationAction.MUTE)

        sel.onDismissMute()
        advanceUntilIdle()

        assertFalse(sel.state.value.askingMute)
        assertEquals(2, sel.state.value.count)
        verifyNoInteractions(rig.change)
    }

    @Test
    fun `unmute unmutes when every selected row is muted`() = runTest {
        val rig = rig()
        val sel = selection(rig)
        sel.selectAll(listOf(a.copy(mutedUntil = Long.MAX_VALUE), b.copy(mutedUntil = Long.MAX_VALUE)))

        sel.onAction(ConversationAction.UNMUTE)
        advanceUntilIdle()

        verify(rig.change).mute(listOf("a", "b"), null)
    }

    @Test
    fun `archive archives the selection, and unarchive brings it back`() = runTest {
        val rig = rig()
        val sel = selection(rig)
        sel.selectAll(listOf(a, b))
        sel.onAction(ConversationAction.ARCHIVE)
        advanceUntilIdle()
        verify(rig.change).archive(listOf("a", "b"), true)

        sel.selectAll(listOf(a.copy(isArchived = true), b.copy(isArchived = true)))
        sel.onAction(ConversationAction.UNARCHIVE)
        advanceUntilIdle()
        verify(rig.change).archive(listOf("a", "b"), false)
    }

    @Test
    fun `mark read marks the selected conversations read`() = runTest {
        val rig = rig()
        val sel = selection(rig)
        sel.selectAll(listOf(a.copy(unreadCount = 3), b))
        assertTrue(ConversationAction.MARK_READ in sel.state.value.actions)

        sel.onAction(ConversationAction.MARK_READ)
        advanceUntilIdle()

        verify(rig.change).markRead(listOf("a", "b"))
    }

    @Test
    fun `mark unread marks the selected conversations unread when none has anything unread`() = runTest {
        val rig = rig()
        val sel = selection(rig)
        sel.selectAll(listOf(a, b))
        assertTrue(ConversationAction.MARK_UNREAD in sel.state.value.actions)

        sel.onAction(ConversationAction.MARK_UNREAD)
        advanceUntilIdle()

        verify(rig.change).markUnread(listOf("a", "b"), true)
    }

    @Test
    fun `an action the selection does not offer does nothing`() = runTest {
        val rig = rig()
        val sel = selection(rig)
        sel.onLongPress(a)

        // Not offered for a chat: close is for whistles, unmute for a chat that is not muted
        sel.onAction(ConversationAction.CLOSE_WHISTLE)
        sel.onAction(ConversationAction.UNMUTE)
        advanceUntilIdle()

        verifyNoInteractions(rig.change, rig.closeWhistle, rig.deleteConversation)
        assertTrue(sel.state.value.isSelecting)
        assertNull(sel.state.value.pendingConfirmation)
    }

    @Test
    fun `a failing bulk action is logged by type only and the mode still ends`() = runTest {
        val rig = rig()
        val did = "did:peer:2.Ez6LSbobPairwise"
        whenever(rig.change.mute(any(), any())).thenThrow(IllegalStateException("unknown did $did"))
        val sel = selection(rig)
        sel.onLongPress(a)
        ShadowLog.clear()

        sel.onAction(ConversationAction.MUTE)
        sel.onMuteChosen(MuteDuration.HOUR)
        advanceUntilIdle()

        val warnings = ShadowLog.getLogsForTag("ConversationSelection").filter { it.type == Log.WARN }
        assertTrue(warnings.any { it.msg == "A conversation action failed: IllegalStateException" })
        assertTrue("no DID in $warnings", warnings.none { it.msg.contains("did:") })
        assertTrue("no throwable on $warnings", warnings.all { it.throwable == null })
        assertFalse(sel.state.value.isSelecting)
    }

    // One confirmation for the destructive ones

    @Test
    fun `delete asks once for the whole selection and deletes nothing until it is confirmed`() = runTest {
        val rig = rig()
        val sel = selection(rig)
        sel.selectAll(listOf(a, b, c))

        sel.onAction(ConversationAction.DELETE)
        advanceUntilIdle()

        assertEquals(ConversationAction.DELETE, sel.state.value.pendingConfirmation)
        assertEquals(3, sel.state.value.count)
        verifyNoInteractions(rig.deleteConversation)
    }

    private fun givenAdminOf(rig: SelectionTestRig, groupId: String) {
        whenever(rig.groupAdmin.invoke(groupId)).thenReturn(flowOf(GroupAdmin(isUs = true, successors = listOf("did:key:zOld", "did:key:zNew"))))
        whenever(rig.groupMembers.invoke(groupId)).thenReturn(flowOf(listOf(GroupMember("Caty", "did:key:zOld"), GroupMember("Dave", "did:key:zNew"))))
    }

    @Test
    fun `deleting the chat of a group we administer asks who takes over, and passes it to the one picked`() = runTest {
        val rig = rig()
        givenAdminOf(rig, "g")
        val sel = selection(rig)
        sel.selectAll(listOf(selectionConversation("g", ConversationType.GROUP)))

        sel.onAction(ConversationAction.DELETE)
        advanceUntilIdle()

        assertEquals(ConversationAction.DELETE, sel.state.value.pendingConfirmation)
        assertEquals("did:key:zOld", sel.state.value.asAdmin?.chosen)
        assertFalse(sel.state.value.passesAdminOn)

        sel.onSuccessorChosen("did:key:zNew")
        sel.onConfirm()
        advanceUntilIdle()

        verify(rig.deleteConversation).invoke("g", false, "did:key:zNew")
    }

    @Test
    fun `deleting several chats asks nobody and says that a group we administer passes on`() = runTest {
        val rig = rig()
        givenAdminOf(rig, "g")
        val sel = selection(rig)
        sel.selectAll(listOf(a, selectionConversation("g", ConversationType.GROUP)))

        sel.onAction(ConversationAction.DELETE)
        advanceUntilIdle()

        assertNull(sel.state.value.asAdmin)
        assertTrue(sel.state.value.passesAdminOn)

        sel.onDismissConfirm()
        assertFalse(sel.state.value.passesAdminOn)
    }

    @Test
    fun `a confirmed delete deletes every selected conversation and ends the mode`() = runTest {
        val rig = rig()
        val sel = selection(rig)
        sel.selectAll(listOf(a, b))
        sel.onAction(ConversationAction.DELETE)

        sel.onConfirm()
        advanceUntilIdle()

        verify(rig.deleteConversation).invoke("a")
        verify(rig.deleteConversation).invoke("b")
        verify(rig.deleteConversation, never()).invoke("c")
        assertFalse(sel.state.value.isSelecting)
        assertNull(sel.state.value.pendingConfirmation)
    }

    @Test
    fun `a chat this device cannot write in yet is deleted here only`() = runTest {
        val rig = SelectionTestRig(mainDispatcherRule.testDispatcher, notReady = setOf("a"))
        val sel = selection(rig)
        sel.selectAll(listOf(a))
        sel.onAction(ConversationAction.DELETE)
        advanceUntilIdle()
        assertFalse(sel.state.value.deleteReachesOtherSide)

        sel.onConfirm(alsoOnOtherSide = true)
        advanceUntilIdle()

        verify(rig.deleteConversation).invoke("a")
        verify(rig.deleteConversation, never()).invoke("a", true)
    }

    @Test
    fun `a chat that is not set up here is not said to be left or written to by its delete`() = runTest {
        for ((notReady, status) in listOf(setOf("a") to null, emptySet<String>() to ConversationStatus.ACTIVE)) {
            val sel = selection(SelectionTestRig(mainDispatcherRule.testDispatcher, notReady = notReady))
            sel.selectAll(listOf(a))
            sel.onAction(ConversationAction.DELETE)
            advanceUntilIdle()

            assertEquals(status, sel.state.value.soleStatus)
        }
    }

    @Test
    fun `every chat of a delete of several is deleted here before the first delete leaves, and the rest wait their gap`() = runTest {
        val rig = rig(maximum = true)
        val sel = selection(rig)
        val left = mutableListOf<String>()
        listOf("a", "b").forEach { id ->
            whenever(rig.deleteConversation.store(id, true)).thenReturn(
                DeleteConversationUseCase.Stored {
                    left += id
                    DeleteConversationUseCase.Result.Success
                },
            )
        }
        sel.selectAll(listOf(a, b))
        sel.onAction(ConversationAction.DELETE)

        sel.onConfirm(alsoOnOtherSide = true)
        runCurrent()

        verify(rig.deleteConversation).store("a", true)
        verify(rig.deleteConversation).store("b", true)
        assertEquals(listOf("a"), left)

        advanceTimeBy(AppConstants.Mailbox.CATCH_UP_GAP_MAX_MS)
        runCurrent()
        assertEquals(listOf("a", "b"), left)
    }

    @Test
    fun `a confirmed delete or close still finishes when the list's scope ends right after the confirmation`() = runTest {
        val rig = rig()
        val listScope = CoroutineScope(SupervisorJob() + mainDispatcherRule.testDispatcher)
        val openWhistle = selectionConversation("w1", type = ConversationType.WHISTLE, status = ConversationStatus.ACTIVE)

        val deleting = rig.factory.create(listScope)
        deleting.selectAll(listOf(a, b, c))
        deleting.onAction(ConversationAction.DELETE)
        deleting.onConfirm()
        val closing = rig.factory.create(listScope)
        closing.onLongPress(openWhistle)
        closing.onAction(ConversationAction.CLOSE_WHISTLE)
        closing.onConfirm()
        // Back from the hidden list, or the app lock, clears the view model before the loop has run.
        listScope.cancel()
        advanceUntilIdle()

        verify(rig.deleteConversation).invoke("a")
        verify(rig.deleteConversation).invoke("b")
        verify(rig.deleteConversation).invoke("c")
        verify(rig.closeWhistle).invoke(eq("w1"), any())
    }

    @Test
    fun `a dismissed confirmation deletes nothing and keeps the selection`() = runTest {
        val rig = rig()
        val sel = selection(rig)
        sel.selectAll(listOf(a, b))
        sel.onAction(ConversationAction.DELETE)

        sel.onDismissConfirm()
        advanceUntilIdle()

        verifyNoInteractions(rig.deleteConversation)
        assertNull(sel.state.value.pendingConfirmation)
        assertEquals(setOf("a", "b"), sel.state.value.selectedIds)
    }

    @Test
    fun `a confirm with nothing pending runs nothing`() = runTest {
        val rig = rig()
        val sel = selection(rig)
        sel.onLongPress(a)

        sel.onConfirm()
        advanceUntilIdle()

        verifyNoInteractions(rig.deleteConversation, rig.closeWhistle)
        assertTrue(sel.state.value.isSelecting)
    }

    @Test
    fun `one failing delete does not stop the others, and is logged by type only`() = runTest {
        val rig = rig()
        whenever(rig.deleteConversation.invoke("a")).thenReturn(DeleteConversationUseCase.Result.Error("SQLiteException"))
        val sel = selection(rig)
        sel.selectAll(listOf(a, b))
        sel.onAction(ConversationAction.DELETE)
        ShadowLog.clear()

        sel.onConfirm()
        advanceUntilIdle()

        verify(rig.deleteConversation).invoke("b")
        val lines = ShadowLog.getLogsForTag("ConversationSelection").filter { it.type == Log.WARN }.map { it.msg }
        assertTrue("Expected the failure's type in $lines", lines.contains("Failed to delete a conversation: SQLiteException"))
    }

    @Test
    fun `failed deletes are told once for the whole selection`() = runTest {
        val rig = rig()
        whenever(rig.deleteConversation.invoke(any(), any(), anyOrNull())).thenReturn(DeleteConversationUseCase.Result.Error("SQLiteException"))
        val sel = selection(rig)
        sel.selectAll(listOf(a, b))
        sel.onAction(ConversationAction.DELETE)

        sel.onConfirm()
        advanceUntilIdle()

        val told = argumentCaptor<AppError>()
        verify(rig.errorHandler).handleError(told.capture(), anyOrNull(), anyOrNull())
        assertEquals(R.string.error_conversation_delete_failed, (told.firstValue as AppError.ActionFailed).messageResId)
    }

    @Test
    fun `a delete that throws is told too`() = runTest {
        val rig = rig()
        whenever(rig.deleteConversation.invoke(any(), any(), anyOrNull())).thenThrow(IllegalStateException("db"))
        val sel = selection(rig)
        sel.onLongPress(a)
        sel.onAction(ConversationAction.DELETE)

        sel.onConfirm()
        advanceUntilIdle()

        verify(rig.errorHandler).handleError(any<AppError>(), anyOrNull(), anyOrNull())
    }

    @Test
    fun `a delete that works tells nobody`() = runTest {
        val rig = rig()
        val sel = selection(rig)
        sel.onLongPress(a)
        sel.onAction(ConversationAction.DELETE)

        sel.onConfirm()
        advanceUntilIdle()

        verifyNoInteractions(rig.errorHandler)
    }

    @Test
    fun `a mute that fails is told`() = runTest {
        val rig = rig()
        whenever(rig.change.mute(any(), any())).thenThrow(IllegalStateException("db"))
        val sel = selection(rig)
        sel.onLongPress(a)

        sel.onAction(ConversationAction.MUTE)
        sel.onMuteChosen(MuteDuration.HOUR)
        advanceUntilIdle()

        val told = argumentCaptor<AppError>()
        verify(rig.errorHandler).handleError(told.capture(), anyOrNull(), anyOrNull())
        assertEquals(R.string.error_conversation_update_failed, (told.firstValue as AppError.ActionFailed).messageResId)
    }

    @Test
    fun `a close that fails is told once`() = runTest {
        val rig = rig()
        whenever(rig.closeWhistle.invoke(any(), any())).thenReturn(Result.Error(AppError.GeneralError()))
        val open = selectionConversation("w1", type = ConversationType.WHISTLE, status = ConversationStatus.ACTIVE)
        val open2 = selectionConversation("w2", type = ConversationType.WHISTLE, status = ConversationStatus.ACTIVE)
        val sel = selection(rig)
        sel.selectAll(listOf(open, open2))
        sel.onAction(ConversationAction.CLOSE_WHISTLE)

        sel.onConfirm()
        advanceUntilIdle()

        val told = argumentCaptor<AppError>()
        verify(rig.errorHandler).handleError(told.capture(), anyOrNull(), anyOrNull())
        assertEquals(R.string.error_whistle_close_failed, (told.firstValue as AppError.ActionFailed).messageResId)
    }

    @Test
    fun `close asks the same confirmation as before, and closes only the open whistles`() = runTest {
        val rig = rig()
        val open = selectionConversation("w1", type = ConversationType.WHISTLE, status = ConversationStatus.ACTIVE)
        val closed = selectionConversation("w2", type = ConversationType.WHISTLE, status = ConversationStatus.CLOSED)
        val sel = selection(rig)
        sel.selectAll(listOf(open, closed))
        assertTrue(ConversationAction.CLOSE_WHISTLE in sel.state.value.actions)

        sel.onAction(ConversationAction.CLOSE_WHISTLE)
        advanceUntilIdle()
        assertEquals(ConversationAction.CLOSE_WHISTLE, sel.state.value.pendingConfirmation)
        verifyNoInteractions(rig.closeWhistle)

        sel.onConfirm()
        advanceUntilIdle()

        verify(rig.closeWhistle).invoke(eq("w1"), any())
        verify(rig.closeWhistle, never()).invoke(eq("w2"), any())
        assertFalse(sel.state.value.isSelecting)
    }

    @Test
    fun `a selection of chats and whistles offers neither pin for the whistle nor close for the chat`() = runTest {
        val sel = selection(rig())
        sel.selectAll(listOf(a, selectionConversation("w", type = ConversationType.WHISTLE)))

        val actions = sel.state.value.actions
        assertFalse(ConversationAction.PIN in actions)
        assertFalse(ConversationAction.UNPIN in actions)
        assertFalse(ConversationAction.CLOSE_WHISTLE in actions)
        assertTrue(ConversationAction.DELETE in actions)
    }

    // Hide asks the secret code

    @Test
    fun `hide asks the code, not the PIN, and the right code hides the selected ids and ends the mode`() = runTest {
        val rig = rig(isCodeSet = true)
        val sel = selection(rig)
        sel.selectAll(listOf(a, b))

        sel.onAction(ConversationAction.HIDE)
        advanceUntilIdle()

        assertTrue(sel.state.value.awaitingCode)
        assertNull(sel.stepUp.state.value)
        verifyNoInteractions(rig.change)

        sel.onCode(SelectionTestRig.CODE)
        advanceUntilIdle()

        verify(rig.change).hide(listOf("a", "b"), true)
        verifyNoInteractions(rig.setHiddenCode)
        assertFalse(sel.state.value.isSelecting)
        assertFalse(sel.state.value.awaitingCode)
    }

    @Test
    fun `a wrong code and a dismissed sheet hide nothing, from the bar and from the sheet of a row`() = runTest {
        for (fromSheet in listOf(false, true)) {
            for (wrong in listOf(true, false)) {
                val case = "fromSheet=$fromSheet wrong=$wrong"
                val rig = rig()
                val sel = selection(rig)
                if (fromSheet) {
                    sel.actOn(a, ConversationAction.HIDE)
                } else {
                    sel.onLongPress(a)
                    sel.onAction(ConversationAction.HIDE)
                }
                advanceUntilIdle()
                assertTrue(case, sel.state.value.awaitingCode)

                if (wrong) sel.onCode(SelectionTestRig.WRONG_CODE) else sel.onCodeDismissed()
                advanceUntilIdle()
                sel.onCode(SelectionTestRig.CODE)
                advanceUntilIdle()

                verifyNoInteractions(rig.change, rig.setHiddenCode)
                assertFalse(case, sel.state.value.awaitingCode)
                assertEquals(case, !fromSheet, sel.state.value.isSelecting)
            }
        }
    }

    @Test
    fun `the answer for a code that comes after the selection was left hides nothing`() = runTest {
        val rig = rig()
        val answer = CompletableDeferred<Boolean>()
        whenever(rig.matchHiddenCode.invoke(any())).doSuspendableAnswer { answer.await() }
        val sel = selection(rig)
        sel.onLongPress(a)
        sel.onAction(ConversationAction.HIDE)
        advanceUntilIdle()
        sel.onCode(SelectionTestRig.CODE)
        runCurrent()

        sel.exit()
        answer.complete(true)
        advanceUntilIdle()

        verifyNoInteractions(rig.change)
    }

    @Test
    fun `with no code set the PIN is followed by the sheet that sets one, and nothing is hidden yet`() = runTest {
        val rig = rig(isCodeSet = false)
        val sel = selection(rig)
        sel.selectAll(listOf(a, b))
        sel.onAction(ConversationAction.HIDE)
        advanceUntilIdle()

        sel.stepUp.typePin()
        advanceUntilIdle()

        assertNull(sel.stepUp.state.value)
        assertFalse(sel.state.value.awaitingCode)
        assertTrue(sel.state.value.awaitingNewCode)
        verifyNoInteractions(rig.change, rig.setHiddenCode)
    }

    @Test
    fun `a new code that is not four to eight digits, or does not match, is refused with its reason`() = runTest {
        val rig = rig(isCodeSet = false)
        val sel = selection(rig)
        sel.onLongPress(a)
        sel.onAction(ConversationAction.HIDE)
        advanceUntilIdle()
        sel.stepUp.typePin()
        advanceUntilIdle()

        sel.onNewCode("123", "123")
        assertEquals(SecretCodeError.INVALID, sel.state.value.newCodeError)
        sel.onNewCode("12ab", "12ab")
        assertEquals(SecretCodeError.INVALID, sel.state.value.newCodeError)
        sel.onNewCode("123456789", "123456789")
        assertEquals(SecretCodeError.INVALID, sel.state.value.newCodeError)
        sel.onNewCode("4821", "4822")
        assertEquals(SecretCodeError.MISMATCH, sel.state.value.newCodeError)
        advanceUntilIdle()

        verifyNoInteractions(rig.setHiddenCode)
        assertTrue(sel.state.value.awaitingNewCode)
    }

    @Test
    fun `a valid new code is saved together with the first hide, and the mode ends`() = runTest {
        val rig = rig(isCodeSet = false)
        val sel = selection(rig)
        sel.selectAll(listOf(a, b))
        sel.onAction(ConversationAction.HIDE)
        advanceUntilIdle()
        sel.stepUp.typePin()
        advanceUntilIdle()

        sel.onNewCode("4821", "4821")
        advanceUntilIdle()

        verify(rig.setHiddenCode).invoke("4821", listOf("a", "b"))
        verifyNoInteractions(rig.change)
        assertFalse(sel.state.value.isSelecting)
        assertFalse(sel.state.value.awaitingNewCode)
    }

    @Test
    fun `a code that could not be written says so and can be tried again`() = runTest {
        val rig = rig(isCodeSet = false)
        whenever(rig.setHiddenCode.invoke(any(), any())).thenThrow(IllegalStateException("disk"))
        val sel = selection(rig)
        sel.onLongPress(a)
        sel.onAction(ConversationAction.HIDE)
        advanceUntilIdle()
        sel.stepUp.typePin()
        advanceUntilIdle()

        sel.onNewCode("4821", "4821")
        advanceUntilIdle()

        assertEquals(SecretCodeError.FAILED, sel.state.value.newCodeError)
        assertTrue(sel.state.value.awaitingNewCode)
        sel.onNewCode("4821", "4821")
        advanceUntilIdle()
        verify(rig.setHiddenCode, times(2)).invoke("4821", listOf("a"))
    }

    @Test
    fun `a dismissed code sheet sets no code and hides nothing`() = runTest {
        val rig = rig(isCodeSet = false)
        val sel = selection(rig)
        sel.onLongPress(a)
        sel.onAction(ConversationAction.HIDE)
        advanceUntilIdle()
        sel.stepUp.typePin()
        advanceUntilIdle()

        sel.onNewCodeDismissed()
        advanceUntilIdle()

        assertFalse(sel.state.value.awaitingNewCode)
        verifyNoInteractions(rig.change, rig.setHiddenCode)
        assertTrue(sel.state.value.isSelecting)
    }

    @Test
    fun `a code asked while none is set takes the PIN and a new code first, then runs the action once`() = runTest {
        val rig = rig(isCodeSet = false)
        val sel = selection(rig)
        var ran = 0

        sel.askCode { ran++ }
        advanceUntilIdle()

        assertNotNull(sel.stepUp.state.value)
        assertFalse(sel.state.value.awaitingCode)
        sel.stepUp.typePin()
        advanceUntilIdle()
        assertTrue(sel.state.value.awaitingNewCode)
        assertEquals(0, ran)

        sel.onNewCode("4821", "4821")
        advanceUntilIdle()

        verify(rig.setHiddenCode).invoke("4821", emptyList())
        assertEquals(1, ran)
    }

    @Test
    fun `a dismissed new code does not leave its action for the next hide`() = runTest {
        val rig = rig(isCodeSet = false)
        val sel = selection(rig)
        var ran = 0
        sel.askCode { ran++ }
        advanceUntilIdle()
        sel.stepUp.typePin()
        advanceUntilIdle()
        sel.onNewCodeDismissed()

        sel.onLongPress(a)
        sel.onAction(ConversationAction.HIDE)
        advanceUntilIdle()
        sel.stepUp.typePin()
        advanceUntilIdle()
        sel.onNewCode("4821", "4821")
        advanceUntilIdle()

        verify(rig.setHiddenCode).invoke("4821", listOf("a"))
        assertEquals(0, ran)
    }

    @Test
    fun `a code entry with no sheet up is ignored`() = runTest {
        val rig = rig(isCodeSet = false)
        val sel = selection(rig)
        sel.onLongPress(a)

        sel.onNewCode("4821", "4821")
        advanceUntilIdle()

        verifyNoInteractions(rig.setHiddenCode)
    }

    @Test
    fun `in the hidden list the selection offers unhide in place of hide, and unhide needs no PIN`() = runTest {
        val rig = rig()
        val sel = selection(rig, inHiddenList = true)
        sel.selectAll(listOf(a.copy(isHidden = true), b.copy(isHidden = true)))
        val actions = sel.state.value.actions
        assertTrue(ConversationAction.UNHIDE in actions)
        assertFalse(ConversationAction.HIDE in actions)

        sel.onAction(ConversationAction.UNHIDE)
        advanceUntilIdle()

        verify(rig.change).hide(listOf("a", "b"), false)
        assertNull(sel.stepUp.state.value)
        assertFalse(sel.state.value.awaitingCode)
    }

    @Test
    fun `a note to self offers only hide and delete`() = runTest {
        val sel = selection(rig())
        sel.onLongPress(selectionConversation("note", type = ConversationType.NOTE_TO_SELF))

        assertEquals(listOf(ConversationAction.HIDE, ConversationAction.DELETE), sel.state.value.actions)
    }

    // The sheet of a single row

    @Test
    fun `an action from the sheet does not enter selection mode, and asks the same confirmation`() = runTest {
        val rig = rig()
        val sel = selection(rig)

        sel.actOn(a, ConversationAction.DELETE)
        advanceUntilIdle()

        assertFalse("the list is not in selection mode", sel.state.value.isSelecting)
        assertEquals(ConversationAction.DELETE, sel.state.value.pendingConfirmation)
        verifyNoInteractions(rig.deleteConversation)

        sel.onConfirm()
        advanceUntilIdle()
        verify(rig.deleteConversation).invoke("a")
        assertNull(sel.state.value.pendingConfirmation)
    }

    @Test
    fun `a dismissed confirmation from the sheet leaves nothing selected`() = runTest {
        val sel = selection(rig())

        sel.actOn(a, ConversationAction.DELETE)
        sel.onDismissConfirm()

        assertTrue(sel.state.value.selectedIds.isEmpty())
        assertNull(sel.state.value.pendingConfirmation)
    }

    @Test
    fun `an action from the sheet applies to that row only`() = runTest {
        val rig = rig()
        val sel = selection(rig)
        sel.onLongPress(b)

        sel.actOn(a, ConversationAction.MUTE)
        sel.onMuteChosen(MuteDuration.ALWAYS)
        advanceUntilIdle()

        verify(rig.change).mute(listOf("a"), Conversation.MUTED_ALWAYS)
        verify(rig.change, never()).mute(eq(listOf("a", "b")), anyOrNull())
    }

    @Test
    fun `the PIN a hide was asked with is never part of the state`() = runTest {
        val rig = rig(isCodeSet = false)
        val sel = selection(rig)
        sel.onLongPress(a)
        sel.onAction(ConversationAction.HIDE)
        advanceUntilIdle()
        sel.stepUp.typePin()
        advanceUntilIdle()

        assertFalse(sel.state.value.toString().contains(PinStepUpTestKit.PIN))
    }
}
