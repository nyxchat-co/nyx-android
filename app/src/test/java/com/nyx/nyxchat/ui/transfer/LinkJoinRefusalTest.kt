package com.nyx.nyxchat.ui.transfer

import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.devices.LinkFrames
import com.nyx.nyxchat.domain.devices.LinkRefusal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class LinkJoinRefusalTest {

    @Test
    fun `each refusal the main device sends has its own message on the joining device`() {
        assertEquals(R.string.link_join_refused_no_subscription, LinkRefusal.NO_SUBSCRIPTION.joinMessageRes())
        assertEquals(R.string.link_join_refused_level, LinkRefusal.LEVEL_BELOW.joinMessageRes())
        assertEquals(R.string.link_join_refused_limit, LinkRefusal.LIMIT.joinMessageRes())
    }

    @Test
    fun `the frame carries the nonce and the reason name, and a reason it does not know is dropped`() {
        val body = LinkFrames.refusedBody("n1", LinkRefusal.LEVEL_BELOW)

        assertEquals(setOf("nonce", "reason"), body.keys().asSequence().toSet())
        assertEquals(LinkRefusal.LEVEL_BELOW, LinkFrames.parseRefused(body)?.reason)
        assertNull(LinkFrames.parseRefused(body.put("reason", "SOMETHING_NEW")))
    }
}
