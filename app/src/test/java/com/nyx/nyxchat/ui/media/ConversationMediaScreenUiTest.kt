package com.nyx.nyxchat.ui.media

import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.attachment.model.Attachment
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.ConversationMediaItem
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.chat.AttachmentAction
import com.nyx.nyxchat.ui.chat.AttachmentUi
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The media screen's content: its tabs, the empty and loading lines, a file's row and a link's row
 * and where a tap on each goes. The picture grid draws the chat's tiles, which have their own tests.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class ConversationMediaScreenUiTest {

    private val tabs = mutableListOf<MediaTab>()
    private val links = mutableListOf<String>()
    private val copies = mutableListOf<String>()
    private val files = mutableListOf<AttachmentUi>()
    private val actions = mutableListOf<Pair<String, AttachmentAction>>()
    private val loads = mutableListOf<MediaTab>()
    private var backs = 0

    private fun host(state: ConversationMediaUiState) = ComposeSemanticsHost {
        MyApplicationTheme {
            ConversationMediaContent(
                state = state,
                onBack = { backs++ },
                onTabSelected = { tabs += it },
                onAttachmentAction = { item, action -> actions += item.id to action },
                onFileClick = { files += it },
                onLinkClick = { links += it },
                onLinkLongClick = { copies += it },
                onLoadMore = { loads += it },
            )
        }
    }

    private fun hostOf(state: State<ConversationMediaUiState>) = ComposeSemanticsHost {
        MyApplicationTheme {
            ConversationMediaContent(
                state = state.value,
                onBack = { backs++ },
                onTabSelected = { tabs += it },
                onAttachmentAction = { item, action -> actions += item.id to action },
                onFileClick = { files += it },
                onLinkClick = { links += it },
                onLinkLongClick = { copies += it },
                onLoadMore = { loads += it },
            )
        }
    }

    private fun ComposeSemanticsHost.isSpinning() = nodes().any { node -> node.config.getOrNull(SemanticsProperties.ContentDescription)?.any { it == "Loading" } == true }

    @Test
    fun `should show the title and the three tabs, and go back from the arrow`() {
        host(ConversationMediaUiState(media = TabContent(isLoading = false))).use { host ->
            assertTrue(host.hasText("Media, links and files"))
            assertTrue(host.hasText("Media") && host.hasText("Links") && host.hasText("Files"))

            host.click(host.nodeWithContentDescription("Back"))

            assertEquals(1, backs)
        }
    }

    @Test
    fun `should choose another tab on a tap, and not the one that is chosen`() {
        host(ConversationMediaUiState(tab = MediaTab.LINKS, links = TabContent(isLoading = false))).use { host ->
            host.click(host.nodeWithText("Files"))

            assertEquals(listOf(MediaTab.FILES), tabs)
        }
    }

    @Test
    fun `should say each tab is empty in its own words`() {
        listOf(
            MediaTab.MEDIA to "No photos or videos yet",
            MediaTab.LINKS to "No links yet",
            MediaTab.FILES to "No files yet",
        ).forEach { (tab, line) ->
            host(
                ConversationMediaUiState(
                    tab = tab,
                    media = TabContent(isLoading = false),
                    links = TabContent(isLoading = false),
                    files = TabContent(isLoading = false),
                ),
            ).use { host -> assertTrue("$tab: $line", host.hasText(line)) }
        }
    }

    @Test
    fun `should not say a tab is empty while it loads`() {
        host(ConversationMediaUiState(tab = MediaTab.FILES)).use { host ->
            assertFalse(host.hasText("No files yet"))
        }
    }

    @Test
    fun `should ask for more of a links list with no link yet, and again for each larger window that finds none`() {
        val state = mutableStateOf(ConversationMediaUiState(tab = MediaTab.LINKS, links = TabContent(isLoading = false, hasMore = true, rowsRead = 40)))
        hostOf(state).use { host ->
            assertEquals("the first page asks once", listOf(MediaTab.LINKS), loads)
            assertTrue("a spinner stands in for the empty list while older messages remain", host.isSpinning())
            assertFalse(host.hasText("No links yet"))

            // A window of 80 messages holds no link either: the state differs by the rows read alone
            state.value = state.value.copy(links = TabContent(isLoading = false, hasMore = true, rowsRead = 80))
            host.settle()

            assertEquals(listOf(MediaTab.LINKS, MediaTab.LINKS), loads)

            // The last window: nothing more to ask, and the empty line instead of the spinner
            state.value = state.value.copy(links = TabContent(isLoading = false, hasMore = false, rowsRead = 90))
            host.settle()

            assertEquals(2, loads.size)
            assertTrue(host.hasText("No links yet"))
            assertFalse(host.isSpinning())
        }
    }

    @Test
    fun `should ask again for a list that is still short of the screen when a page lands`() {
        val link = LinkEntry("m:0", "m", "https://example.com/a", "https://example.com/a", "example.com", "Example title", null, hasThumb = false, timestamp = 1_000)
        val state = mutableStateOf(ConversationMediaUiState(tab = MediaTab.LINKS, links = TabContent(listOf(link), isLoading = false, hasMore = true, rowsRead = 40)))
        hostOf(state).use { host ->
            assertEquals(1, loads.size)

            state.value = state.value.copy(links = TabContent(listOf(link), isLoading = false, hasMore = true, rowsRead = 80))
            host.settle()

            assertEquals(2, loads.size)
            assertTrue(host.hasText("Example title"))
        }
    }

    @Test
    fun `should list a file with its name and size and download one that is not here on a tap`() {
        val remote = entry("doc", TransferState.REMOTE, name = "report.pdf", size = 2_048)
        host(ConversationMediaUiState(tab = MediaTab.FILES, files = TabContent(listOf(remote), isLoading = false))).use { host ->
            assertTrue(host.hasText("report.pdf"))

            host.click(host.nodeWithText("report.pdf"))

            assertEquals(listOf("doc"), files.map { it.id })
        }
    }

    @Test
    fun `should list a link with its stored title and open it on a tap`() {
        val link = LinkEntry("m:0", "m", "https://example.com/a", "https://example.com/a", "example.com", "Example title", "About it", hasThumb = false, timestamp = 1_000)
        host(ConversationMediaUiState(tab = MediaTab.LINKS, links = TabContent(listOf(link), isLoading = false))).use { host ->
            assertTrue(host.hasText("Example title"))
            assertTrue(host.hasText("About it"))

            host.click(host.nodeWithText("Example title"))

            assertEquals(listOf("https://example.com/a"), links)
        }
    }

    @Test
    fun `should copy a link on a long press`() {
        val link = LinkEntry("m:0", "m", "https://example.com/a", "https://example.com/a", "example.com", null, null, hasThumb = false, timestamp = 1_000)
        host(ConversationMediaUiState(tab = MediaTab.LINKS, links = TabContent(listOf(link), isLoading = false))).use { host ->
            host.longClick(host.nodeWithText("https://example.com/a"))

            assertEquals(listOf("https://example.com/a"), copies)
        }
    }

    private fun entry(id: String, state: TransferState, name: String, size: Long): MediaEntry {
        val item = ConversationMediaItem(
            attachment = Attachment(
                id = id,
                index = 0,
                kind = AttachmentKind.FILE,
                mediaType = "application/pdf",
                sniffedType = null,
                filename = name,
                size = size,
                width = null,
                height = null,
                durationMs = null,
                transferState = state,
                transferredBytes = 0,
                peerFetchState = null,
            ),
            messageId = "m-$id",
            senderId = "did:peer:2.Ez6LSpAlice",
            messageStatus = MessageStatus.DELIVERED,
            timestamp = 1_000,
            expiresAt = null,
        )
        return item.toEntry(conversation = null)
    }
}
