package com.nyx.nyxchat.data.linkpreview

import com.nyx.nyxchat.data.tor.routeStore
import com.nyx.nyxchat.domain.model.LinkPreview
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/** [RoutedLinkPreviewSource]: while all chats go through Tor no preview is made and the fetcher is never asked. */
class RoutedLinkPreviewSourceTest {

    private val fetcher: LinkPreviewFetcher = mock()
    private val preview = LinkPreview(url = "https://example.test/", title = "Hello")

    @Test
    fun `with the route on Tor there is no preview and the fetcher is not asked`() = runBlocking<Unit> {
        val source = RoutedLinkPreviewSource(fetcher, routeStore(torForAll = true))

        assertNull(source.fetch("https://example.test/"))

        verify(fetcher, never()).fetch(any())
    }

    @Test
    fun `with the route on the clearnet the fetcher's preview is the preview`() = runBlocking<Unit> {
        whenever(fetcher.fetch("https://example.test/")).thenReturn(preview)
        val source = RoutedLinkPreviewSource(fetcher, routeStore())

        assertEquals(preview, source.fetch("https://example.test/"))
    }

    @Test
    fun `turning Tor on stops previews at once, and turning it off brings them back`() = runBlocking<Unit> {
        whenever(fetcher.fetch(any())).thenReturn(preview)
        val store = routeStore()
        val source = RoutedLinkPreviewSource(fetcher, store)

        store.setLevel(PrivacyLevel.TOR)
        assertNull(source.fetch("https://example.test/"))
        store.setLevel(PrivacyLevel.STANDARD)
        assertEquals(preview, source.fetch("https://example.test/"))
    }
}
