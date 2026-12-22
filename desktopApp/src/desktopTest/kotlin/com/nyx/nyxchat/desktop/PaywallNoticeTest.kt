package com.nyx.nyxchat.desktop

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import com.nyx.nyxchat.domain.pay.PaywallReason
import com.nyx.nyxchat.domain.pay.PaywallRequests
import kotlin.test.Test
import kotlin.test.assertNull

@OptIn(ExperimentalTestApi::class)
class PaywallNoticeTest {
    private val requests = PaywallRequests()

    @Test
    fun `a call that needs a subscription tells the linked device the account's subscription is the main device's, and OK clears the request`() = runComposeUiTest {
        setContent { PaywallNotice(requests) }
        requests.open(PaywallReason.CALL)
        waitForIdle()

        onNodeWithText("Linked devices need the account’s subscription.").assertIsDisplayed()
        onNodeWithText("OK").performClick()
        waitForIdle()

        assertNull(requests.pending.value)
    }
}
