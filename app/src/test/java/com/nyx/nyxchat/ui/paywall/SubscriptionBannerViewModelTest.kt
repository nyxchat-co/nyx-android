package com.nyx.nyxchat.ui.paywall

import com.nyx.nyxchat.domain.pay.FakeFacts
import com.nyx.nyxchat.domain.pay.FakePlayStore
import com.nyx.nyxchat.domain.pay.FakeUiState
import com.nyx.nyxchat.domain.pay.PaywallReason
import com.nyx.nyxchat.domain.pay.PaywallRequests
import com.nyx.nyxchat.domain.pay.subscriptionUseCase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubscriptionBannerViewModelTest {
    private val requests = PaywallRequests()

    private fun viewModel(enforced: Boolean, lapsed: Boolean) = SubscriptionBannerViewModel(
        subscriptionUseCase(FakeUiState(enforcedNow = enforced), FakeFacts(lapsedNow = lapsed), FakePlayStore()),
        requests,
    )

    @Test
    fun `the banner shows while enforced and ended`() = runTest {
        assertTrue(viewModel(enforced = true, lapsed = true).visible.first())
    }

    @Test
    fun `the banner is hidden while the mediator does not enforce, and for a person who never subscribed`() = runTest {
        assertFalse(viewModel(enforced = false, lapsed = true).visible.first())
        assertFalse(viewModel(enforced = true, lapsed = false).visible.first())
    }

    @Test
    fun `closing the banner hides it for the session`() = runTest {
        val vm = viewModel(enforced = true, lapsed = true)

        vm.dismiss()

        assertFalse(vm.visible.first())
    }

    @Test
    fun `See plans opens the paywall`() {
        viewModel(enforced = true, lapsed = true).openPaywall()

        assertEquals(PaywallReason.SETTINGS, requests.pending.value)
    }
}
