package com.nyx.nyxchat.ui.paywall

import com.nyx.nyxchat.domain.pay.PaywallReason
import org.junit.Assert.assertEquals
import org.junit.Test

class PaywallCompareTest {
    @Test
    fun `the table shows for every reason but a plan change, and never on a linked device`() {
        val shown = PaywallReason.entries.filter { showsCompare(it, linked = false) }
        assertEquals(PaywallReason.entries - PaywallReason.CHANGE, shown)
        assertEquals(emptyList<PaywallReason>(), PaywallReason.entries.filter { showsCompare(it, linked = true) })
    }
}
