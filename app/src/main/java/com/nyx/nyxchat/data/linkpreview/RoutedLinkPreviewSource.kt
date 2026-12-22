package com.nyx.nyxchat.data.linkpreview

import com.nyx.nyxchat.data.tor.MediatorRouteStore
import com.nyx.nyxchat.domain.linkpreview.LinkPreviewSource
import com.nyx.nyxchat.domain.model.LinkPreview
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The link previews of the app: [LinkPreviewFetcher]'s, and none while all chats go through Tor
 * ("Use Tor for all chats", `docs/protocols/whistles.md`, "Messages, receipts and the ratchet"). The sender's phone would fetch the linked
 * third-party page itself, and Tor's port cannot leave for the clearnet, so the message goes out as
 * plain text. The fetcher's own client carries the [com.nyx.nyxchat.data.network.security.ClearnetGate]
 * as well; this answers before any request is built.
 */
@Singleton
class RoutedLinkPreviewSource @Inject constructor(
    private val fetcher: LinkPreviewFetcher,
    private val route: MediatorRouteStore,
) : LinkPreviewSource {
    override suspend fun fetch(url: String): LinkPreview? = if (route.isTor) null else fetcher.fetch(url)
}
