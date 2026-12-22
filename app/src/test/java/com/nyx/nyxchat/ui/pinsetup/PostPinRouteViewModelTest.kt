package com.nyx.nyxchat.ui.pinsetup

import com.nyx.nyxchat.domain.backup.RestoreFlowStore
import com.nyx.nyxchat.domain.backup.RestoreMode
import com.nyx.nyxchat.ui.Destinations
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PostPinRouteViewModelTest {
    private val flow = RestoreFlowStore()
    private val viewModel = PostPinRouteViewModel(flow)

    @Test
    fun `without a restore the PIN leads on to the choice of a privacy level`() {
        assertEquals(Destinations.PRIVACY_LEVEL_SETUP, viewModel.nextRoute())
        assertFalse(viewModel.isRestore)
    }

    @Test
    fun `a chosen file restore skips the profile steps`() {
        flow.choose(RestoreMode.FromFile)
        assertEquals(Destinations.RESTORE_FILE, viewModel.nextRoute())
        assertTrue(viewModel.isRestore)
    }

    @Test
    fun `a link chooses the privacy level before the code`() {
        flow.choose(RestoreMode.LinkDevice)
        assertEquals(Destinations.PRIVACY_LEVEL_SETUP, viewModel.nextRoute())
    }

    @Test
    fun `a chosen transfer goes to the transfer screen`() {
        flow.choose(RestoreMode.FromTransfer)
        assertEquals(Destinations.RESTORE_TRANSFER, viewModel.nextRoute())
    }
}
