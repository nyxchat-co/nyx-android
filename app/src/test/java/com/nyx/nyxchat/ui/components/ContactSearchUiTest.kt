package com.nyx.nyxchat.ui.components

import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.font.FontWeight
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.model.RecentContact
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What the contacts of the People search show: the name beside or under every avatar, and the
 * match marked in the theme's secondary colour.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class ContactSearchUiTest {

    private val alice = RecentContact(userId = "alice", displayName = "Alice Johnson", avatarUrl = null, lastContactedAt = 1L)

    @Test
    fun `should show the name of a contact that matched, and open the contact when tapped`() {
        val opened = mutableListOf<RecentContact>()
        ComposeSemanticsHost {
            MyApplicationTheme {
                PeopleSearchResult(contact = alice, searchQuery = "joh", onContactClick = { opened += it })
            }
        }.use { host ->
            host.click(host.nodeWithText("Alice Johnson"))

            assertEquals(listOf(alice), opened)
        }
    }

    @Test
    fun `should mark the match in semibold over a wash and leave the rest as it is`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                PeopleSearchResult(contact = alice, searchQuery = "joh", onContactClick = {})
            }
        }.use { host ->
            val text = host.unmergedNodeWithText("Alice Johnson").annotatedText()

            val marked = text.spanStyles.filter { it.item.fontWeight == FontWeight.SemiBold }
            assertEquals(listOf("Joh"), marked.map { text.text.substring(it.start, it.end) })
        }
    }

    @Test
    fun `should name each recent contact under its avatar, and open it when the name is tapped`() {
        val bob = RecentContact(userId = "bob", displayName = "Bob Smith", avatarUrl = null, lastContactedAt = 2L)
        val opened = mutableListOf<RecentContact>()
        ComposeSemanticsHost {
            MyApplicationTheme {
                RecentContactsSection(recentContacts = listOf(alice, bob), onContactClick = { opened += it })
            }
        }.use { host ->
            host.click(host.nodeWithText("Bob Smith"))

            assertTrue(host.hasText("Alice Johnson"))
            assertEquals(listOf(bob), opened)
        }
    }

    private fun SemanticsNode.annotatedText() = config.getOrNull(SemanticsProperties.Text)!!.single()
}
