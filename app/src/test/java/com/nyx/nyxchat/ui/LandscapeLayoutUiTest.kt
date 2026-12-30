package com.nyx.nyxchat.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.ui.aboutyou.AboutYouContent
import com.nyx.nyxchat.ui.chat.GroupMemberUi
import com.nyx.nyxchat.ui.chat.components.ForwardPickerContent
import com.nyx.nyxchat.ui.chat.components.GroupMembersSheetContent
import com.nyx.nyxchat.ui.chat.selection.ForwardPickerState
import com.nyx.nyxchat.ui.components.PinEntryBody
import com.nyx.nyxchat.ui.invite.InviteLinkConfirmationContent
import com.nyx.nyxchat.ui.login.FingerprintColumn
import com.nyx.nyxchat.ui.login.PinInputSection
import com.nyx.nyxchat.ui.pinsetup.PinSetupContent
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import com.nyx.nyxchat.ui.welcome.WelcomeContent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The screens on a phone turned sideways (800 x 360 dp): what does not fit scrolls, and a key or a
 * button that is not on screen yet is one scroll away. One pixel is one dp at mdpi.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class, qualifiers = "w800dp-h360dp-land-mdpi")
class LandscapeLayoutUiTest {

    private val digitTags = "0123456789".map { NyxTestTags.pinKey(it.toString()) }

    private fun ComposeSemanticsHost.tagged(tag: String): SemanticsNode? = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == tag }

    private fun SemanticsNode.clickable(): SemanticsNode? {
        if (config.getOrNull(SemanticsActions.OnClick) != null) return this
        return children.firstNotNullOfOrNull { it.clickable() }
    }

    private fun ComposeSemanticsHost.scrollContainer(): SemanticsNode = nodes().first { it.config.contains(SemanticsProperties.VerticalScrollAxisRange) }

    /** Scrolls the page to its end, as a finger flung upwards does, and lets it settle. */
    private fun ComposeSemanticsHost.scrollToEnd() {
        val container = scrollContainer()
        val range = container.config[SemanticsProperties.VerticalScrollAxisRange]
        val scrollBy = container.config.getOrNull(SemanticsActions.ScrollBy)?.action
        assertNotNull("the page has no scroll action", scrollBy)
        scrollBy!!.invoke(0f, range.maxValue())
        settle()
    }

    private fun ComposeSemanticsHost.isOnScreen(node: SemanticsNode): Boolean {
        val screen = nodes().first().boundsInRoot
        val bounds = node.boundsInRoot
        return bounds.top >= screen.top && bounds.bottom <= screen.bottom && bounds.left >= screen.left && bounds.right <= screen.right
    }

    @Composable
    private fun Body(onDigit: (String) -> Unit = {}) {
        MyApplicationTheme {
            Box(modifier = Modifier.fillMaxSize()) {
                PinEntryBody(
                    title = "Title",
                    subtitle = "Subtitle",
                    enteredPin = "123456",
                    isError = false,
                    onDigitPressed = onDigit,
                    onBackspacePressed = {},
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }

    @Test
    fun `every key of the PIN pad is shown and clickable on a short screen, at the touch target or more`() {
        val pressed = mutableListOf<String>()
        ComposeSemanticsHost { Body(onDigit = { pressed += it }) }.use { host ->
            val keys = (digitTags + NyxTestTags.PIN_KEY_BACKSPACE).map { checkNotNull(host.tagged(it)) { "key $it" } }
            keys.forEach { key ->
                assertNotNull(key.clickable())
                assertTrue("a key keeps the touch target", key.size.width >= 48 && key.size.height >= 48)
            }
            "0123456789".forEach { digit -> host.click(host.tagged(NyxTestTags.pinKey(digit.toString()))!!.clickable()!!) }
            assertEquals("0123456789".map { it.toString() }, pressed)
        }
    }

    @Test
    fun `the PIN pad fits or scrolls to every key`() {
        ComposeSemanticsHost { Body() }.use { host ->
            host.scrollToEnd()
            (digitTags + NyxTestTags.PIN_KEY_BACKSPACE).forEach { tag ->
                assertTrue("$tag is on screen at the end of the scroll", host.isOnScreen(host.tagged(tag)!!))
            }
        }
    }

    @Test
    fun `the PIN setup keys are reachable on a short screen`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                PinSetupContent(
                    title = "Set up your pin code",
                    subtitle = "Choose a PIN",
                    enteredPin = "123456",
                    isError = false,
                    onDigitPressed = {},
                    onBackspacePressed = {},
                )
            }
        }.use { host ->
            host.scrollToEnd()
            digitTags.forEach { tag -> assertTrue("$tag is on screen", host.isOnScreen(host.tagged(tag)!!)) }
        }
    }

    @Test
    fun `a sheet taller than the screen scrolls, and its last button is reachable`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    InviteLinkConfirmationContent(name = "Alice", onConfirm = {}, onDismiss = {})
                }
            }
        }.use { host ->
            host.scrollToEnd()
            val buttons = host.nodes().filter { it.config.contains(SemanticsActions.OnClick) }
            assertTrue("the sheet has buttons", buttons.isNotEmpty())
            buttons.forEach { assertTrue("a button is on screen at the end of the scroll", host.isOnScreen(it)) }
        }
    }

    private fun text(id: Int): String = RuntimeEnvironment.getApplication().getString(id)

    private fun ComposeSemanticsHost.isWithin(node: SemanticsNode, container: SemanticsNode): Boolean {
        val outer = container.boundsInRoot
        val bounds = node.boundsInRoot
        return bounds.top >= outer.top && bounds.bottom <= outer.bottom && bounds.left >= outer.left && bounds.right <= outer.right
    }

    private fun ComposeSemanticsHost.scrollRange() = scrollContainer().config[SemanticsProperties.VerticalScrollAxisRange]

    @Test
    fun `the Welcome page keeps its heading, subtitle and Set up button on a short screen`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                WelcomeContent(
                    currentLanguageCode = "EN",
                    changeLanguageLabel = "Change language",
                    isLoading = false,
                    onLanguageClick = {},
                    onRestoreClick = {},
                    onSetupClick = {},
                )
            }
        }.use { host ->
            // The top section keeps its natural height, so the page is taller than the screen and scrolls
            assertTrue("the page scrolls", host.scrollRange().maxValue() > 0f)
            val heading = host.nodeWithText(text(R.string.welcome_chat_better))
            val subtitle = host.nodeWithText(text(R.string.welcome_subtitle))
            assertTrue("the heading is drawn whole", heading.size.height >= 48 && host.isOnScreen(heading))
            assertTrue("the subtitle is drawn", subtitle.size.height > 0 && subtitle.boundsInRoot.top >= heading.boundsInRoot.bottom)
            host.scrollToEnd()
            val setUp = host.nodeWithText(text(R.string.welcome_set_up))
            assertTrue("Set up is on screen", host.isOnScreen(setUp))
            assertNotNull(setUp.clickable())
        }
    }

    @Test
    fun `Use PIN instead is clickable and on screen after a scroll on the fingerprint page`() {
        var switched = false
        ComposeSemanticsHost {
            MyApplicationTheme {
                FingerprintColumn(onUsePinClick = { switched = true }, onFingerprintClick = {})
            }
        }.use { host ->
            assertTrue("the page scrolls", host.scrollRange().maxValue() > 0f)
            val link = host.nodeWithText(text(R.string.login_use_pin_instead))
            assertTrue("the link keeps its height", link.size.height >= 48)
            host.scrollToEnd()
            assertTrue(host.isOnScreen(host.nodeWithText(text(R.string.login_use_pin_instead))))
            host.click(host.nodeWithText(text(R.string.login_use_pin_instead)).clickable()!!)
            assertTrue(switched)
        }
    }

    @Test
    fun `the PIN pad of the login shows the digits it is restored with`() {
        fun progress(initial: String): String? {
            var found: String? = null
            ComposeSemanticsHost {
                MyApplicationTheme {
                    PinInputSection(
                        isError = false,
                        errorMessage = "",
                        isLockedOut = false,
                        lockoutMessage = "",
                        shouldResetPin = false,
                        initialPin = initial,
                        onPinChange = {},
                        onPinResetHandled = {},
                    )
                }
            }.use { host ->
                found = host.nodes().firstNotNullOfOrNull { node -> node.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull { it.contains("of 6") || it.contains("digit") } }
            }
            return found
        }

        val empty = text(R.string.content_desc_pin_progress).format(0, 6)
        val three = text(R.string.content_desc_pin_progress).format(3, 6)
        assertEquals(empty, progress(""))
        assertEquals(three, progress("123"))
    }

    @Test
    fun `the name page keeps its title in the scroll and Next pinned at the bottom`() {
        ComposeSemanticsHost {
            MyApplicationTheme { AboutYouContent(displayName = "Alice", onDisplayNameChange = {}, onNext = {}) }
        }.use { host ->
            val title = host.nodeWithText(text(R.string.about_you_title))
            assertEquals("the title sits 20dp from the top", 20f, title.boundsInRoot.top, 0.5f)
            val next = host.nodeWithText(text(R.string.about_you_next))
            assertTrue("Next is on screen without scrolling", host.isOnScreen(next))
            assertNotNull(next.clickable())
        }
    }

    private fun conversation(id: Int) = Conversation(
        id = "c$id",
        name = "Chat $id",
        participants = listOf(
            Participant("did:key:zc$id", "Chat $id", null, ParticipantRole.MEMBER, 0L, isCurrentUser = false),
            Participant("did:key:zme", "Me", null, ParticipantRole.MEMBER, 0L, isCurrentUser = true),
        ),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 0,
        updatedAt = id.toLong(),
        type = ConversationType.DIRECT,
        status = ConversationStatus.ACTIVE,
        avatarUrl = null,
    )

    @Test
    fun `the forward picker keeps the comment field and Send on screen above a long list`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                Column(modifier = Modifier.height(240.dp).testTag("sheet")) {
                    ForwardPickerContent(
                        state = ForwardPickerState(candidates = (1..12).map(::conversation), selectedIds = setOf("c1")),
                        onQueryChange = {},
                        onCommentChange = {},
                        onToggle = {},
                        onSend = {},
                        onCancel = {},
                    )
                }
            }
        }.use { host ->
            val sheet = checkNotNull(host.tagged("sheet"))
            val send = host.nodes().first { node -> node.config.getOrNull(SemanticsProperties.Text)?.any { it.text.startsWith("Send to") } == true }
            assertTrue("Send is inside the sheet", host.isWithin(send, sheet) && send.size.height > 0)
            val comment = host.nodeWithText(text(R.string.forward_comment_hint))
            assertTrue("the comment field is inside the sheet", host.isWithin(comment, sheet) && comment.size.height > 0)
        }
    }

    @Test
    fun `the group members sheet keeps Add members on screen under a long list`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                Column(modifier = Modifier.height(240.dp).testTag("sheet")) {
                    GroupMembersSheetContent(
                        modifier = Modifier.weight(1f, fill = false),
                        members = (1..12).map { GroupMemberUi(groupDid = "did:key:z$it", name = "Member $it", isSelf = false) },
                        onAddMembersClick = {},
                    )
                }
            }
        }.use { host ->
            val sheet = checkNotNull(host.tagged("sheet"))
            val add = host.nodeWithText(text(R.string.group_members_add))
            assertTrue("Add members is inside the sheet", host.isWithin(add, sheet) && add.size.height > 0)
            assertNotNull(add.clickable())
        }
    }
}
