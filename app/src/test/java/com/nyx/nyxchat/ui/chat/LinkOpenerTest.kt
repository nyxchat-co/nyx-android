package com.nyx.nyxchat.ui.chat

import android.content.Context
import com.nyx.nyxchat.domain.control.ContactFingerprint
import com.nyx.nyxchat.domain.control.VerifyLinkCodec
import com.nyx.nyxchat.domain.invite.InviteLinkCodec
import org.junit.Assert.assertFalse
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify

/**
 * A verification link is never opened from inside a chat. The text of a message and the card of a
 * link preview both end in [LinkOpener.open]; a preview keeps the address as the peer wrote it, so
 * the capital spelling of the scheme and host has to be refused here too.
 */
class LinkOpenerTest {

    private val context: Context = mock()
    private val payload = ContactFingerprint.linkPayload("did:peer:2.Ez6LSmine", "did:peer:2.Ez6LStheirs")

    @Test
    fun `should refuse a verification link as it was sent`() {
        assertFalse(LinkOpener.open(context, VerifyLinkCodec.encode("did:peer:2.Ez6LSmine", "did:peer:2.Ez6LStheirs")))

        verify(context, never()).startActivity(any())
    }

    @Test
    fun `should refuse a verification link of a preview card in capitals`() {
        assertFalse(LinkOpener.open(context, "HTTPS://${InviteLinkCodec.INVITE_HOST}/v#$payload"))
        assertFalse(LinkOpener.open(context, "HTTPS://${InviteLinkCodec.INVITE_HOST.uppercase()}/v#$payload"))

        verify(context, never()).startActivity(any())
    }
}
