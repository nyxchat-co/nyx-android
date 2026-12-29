package com.nyx.nyxchat.ui.paywall

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nyx.nyxchat.R
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.pay.PaywallReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class PaywallReasonTextTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun text(reason: PaywallReason, codesOnly: Boolean) = context.getString(reasonText(reason, codesOnly))

    @Test
    fun `where the reason is a pick, a build that sells no plan sends to the site for a code and the play build still offers plans`() {
        listOf(PaywallReason.ARRIVAL, PaywallReason.SETUP, PaywallReason.SETTINGS).forEach { reason ->
            val codes = text(reason, codesOnly = true)
            assertTrue("$reason: $codes", codes.contains("nyxchat.co") && codes.contains("redeem"))
            assertFalse("$reason: $codes", codes.contains("plan"))
            assertTrue(text(reason, codesOnly = false).contains("Pick a plan"))
        }
    }

    @Test
    fun `a reason that is not a pick reads the same in every build`() {
        listOf(PaywallReason.GROUP, PaywallReason.CALL, PaywallReason.FIRST_CONTACT, PaywallReason.LINKED, PaywallReason.CHANGE).forEach { reason ->
            assertEquals("$reason", text(reason, codesOnly = false), text(reason, codesOnly = true))
        }
    }

    @Test
    fun `the two reasons that are a pick lead with the free month where it can start, and a gate keeps its own line`() {
        listOf(PaywallReason.ARRIVAL, PaywallReason.SETUP, PaywallReason.SETTINGS).forEach { reason ->
            val text = context.getString(reasonText(reason, codesOnly = true, trial = true))
            assertTrue("$reason: $text", text.contains("free for 30 days") && text.contains("No card, no account"))
        }
        listOf(PaywallReason.GROUP, PaywallReason.CALL, PaywallReason.FIRST_CONTACT).forEach { reason ->
            assertEquals("$reason", text(reason, codesOnly = true), context.getString(reasonText(reason, codesOnly = true, trial = true)))
        }
    }

    @Test
    fun `the contact reason is followed by a note that both use Nyx for free`() {
        val note = context.getString(R.string.paywall_reason_contact_note)
        assertTrue(note, note.startsWith("You both use Nyx for free.") && note.endsWith("The other stays free."))
        assertTrue(context.getString(R.string.paywall_reason_contact).startsWith("One of you needs a subscription"))
    }
}
