package com.nyx.nyxchat.ui.chat

import com.nyx.nyxchat.domain.control.VerifyLinkCodec
import com.nyx.nyxchat.utils.PlatformContext

/**
 * Opens a link in whatever app takes it: no custom tab, nothing of Nyx's inside the page. Only
 * http and https are opened, and never a verification link: it would come back to Nyx's own link
 * activity, and a link only verifies from the channel outside Nyx.
 */
internal object LinkOpener {

    /** Opens [url]; false when it is not a web link, is a verification link, or no app takes it. */
    fun open(context: PlatformContext, url: String): Boolean {
        if (VerifyLinkCodec.pointsAtVerification(url)) return false
        return openWebLink(context, url)
    }
}
