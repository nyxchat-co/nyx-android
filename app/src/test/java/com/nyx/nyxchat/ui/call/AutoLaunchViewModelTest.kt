package com.nyx.nyxchat.ui.call

import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.call.AutoLaunchPrompt
import com.nyx.nyxchat.domain.call.CallController
import com.nyx.nyxchat.domain.call.LockScreenCallsPrompt
import com.nyx.nyxchat.domain.call.model.CallState
import com.nyx.nyxchat.domain.gcall.GroupCallRinger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock

class AutoLaunchViewModelTest {
    private val autoVisible = MutableStateFlow(true)
    private val lockVisible = MutableStateFlow(false)
    private val lockShown = MutableStateFlow(false)
    private val locked = MutableStateFlow(false)
    private val authenticated = MutableStateFlow(true)

    private val auto = mock<AutoLaunchPrompt> { on { visible } doReturn autoVisible }
    private val lock = mock<LockScreenCallsPrompt> {
        on { visible } doReturn lockVisible
        on { shownInProcess } doReturn lockShown
    }
    private val auth = mock<AuthenticationStateManager> {
        on { isLocked } doReturn locked
        on { isAuthenticated } doReturn authenticated
    }
    private val calls = mock<CallController> { on { state } doReturn MutableStateFlow(CallState()) }

    @Test
    fun `should wait for the lock-screen sheet and for the app lock`() = runTest {
        val viewModel = AutoLaunchViewModel(auto, lock, auth, calls)
        val open = viewModel.visible.first()

        lockVisible.value = true
        val lockSheetDue = viewModel.visible.first()
        lockVisible.value = false
        lockShown.value = true
        val lockSheetWasShown = viewModel.visible.first()
        lockShown.value = false
        locked.value = true
        val appLocked = viewModel.visible.first()

        assertEquals(listOf(true, false, false, false), listOf(open, lockSheetDue, lockSheetWasShown, appLocked))
    }

    @Test
    fun `should keep the lock-screen sheet away once the auto-launch sheet came up in this visit, unless a ring was hidden`() = runTest {
        val shown = MutableStateFlow(false)
        val autoLaunch = mock<AutoLaunchPrompt> { on { shownInProcess } doReturn shown }
        val hidden = MutableStateFlow(false)
        val lockScreen = mock<LockScreenCallsPrompt> {
            on { visible } doReturn MutableStateFlow(true)
            on { ringHidden } doReturn hidden
        }
        val rings = MutableStateFlow(emptySet<String>())
        val ringer = mock<GroupCallRinger> { on { ringing } doReturn rings }
        val viewModel = LockScreenCallsViewModel(lockScreen, autoLaunch, auth, calls, ringer)

        val before = viewModel.visible.first()
        shown.value = true
        val after = viewModel.visible.first()
        hidden.value = true
        val afterAHiddenRing = viewModel.visible.first()
        rings.value = setOf("c")
        val whileAGroupRings = viewModel.visible.first()

        assertEquals(listOf(true, false, true, false), listOf(before, after, afterAHiddenRing, whileAGroupRings))
    }
}
