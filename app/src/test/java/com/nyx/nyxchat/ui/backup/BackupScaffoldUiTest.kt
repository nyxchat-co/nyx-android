package com.nyx.nyxchat.ui.backup

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BackupScaffoldUiTest {
    @Test
    fun `verify fields sit in a scrollable column`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                BackupScaffold(title = "Create backup") {
                    repeat(3) { n ->
                        PhraseTextField(
                            state = TextFieldState(),
                            label = "Word $n",
                            imeAction = if (n == 2) ImeAction.Done else ImeAction.Next,
                        )
                    }
                    Box(Modifier.height(2000.dp))
                }
            }
        }.use { host ->
            val scrollable = host.unmergedNodes().filter { it.config.getOrNull(SemanticsActions.ScrollBy) != null }
            assertTrue("the content scrolls, so a keyboard cannot hide the lower fields", scrollable.isNotEmpty())
            assertNotNull(host.unmergedNodeWithText("Word 2"))
        }
    }

    @Test
    fun `verify the main button floats over content that scrolls`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                BackupActionScaffold(
                    title = "Create backup",
                    button = { BackupBottomActions(primaryText = "Start", onPrimary = {}, modifier = it) },
                ) {
                    Box(Modifier.height(2000.dp))
                }
            }
        }.use { host ->
            assertTrue(host.hasText("Start"))
            assertTrue(host.unmergedNodes().any { it.config.getOrNull(SemanticsActions.ScrollBy) != null })
        }
    }

    @Test
    fun `verify a step without a main action shows no button`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                BackupActionScaffold(
                    title = "Create backup",
                    button = { BackupBottomActions(primaryText = "Start", onPrimary = {}, modifier = it) },
                    showButton = false,
                ) {}
            }
        }.use { host ->
            assertFalse(host.hasText("Start"))
        }
    }

    @Test
    fun `verify the title scrolls away under a bar that keeps the arrow`() {
        val back = RuntimeEnvironment.getApplication().getString(R.string.settings_content_desc_back)
        ComposeSemanticsHost {
            MyApplicationTheme {
                BackupScaffold(title = "Create backup", onBack = {}) { Box(Modifier.height(2000.dp)) }
            }
        }.use { host ->
            assertEquals("only the large title is read at rest", 1, host.titleCount("Create backup"))
            host.scrollToEnd()
            assertTrue("the arrow stays after scrolling", host.nodeWithContentDescription(back).boundsInRoot.bottom > 0f)
            assertEquals("the small title joins once the large one is gone", 2, host.titleCount("Create backup"))
            assertTrue(host.largeTitle("Create backup").boundsInRoot.bottom <= 0f)
        }
        ComposeSemanticsHost {
            MyApplicationTheme {
                BackupScaffold(title = "Create backup") { Box(Modifier.height(2000.dp)) }
            }
        }.use { host ->
            host.scrollToEnd()
            assertEquals("no arrow, no bar, no small title", 1, host.titleCount("Create backup"))
            assertTrue("the title scrolled with the content", host.largeTitle("Create backup").boundsInRoot.bottom <= 0f)
        }
    }

    private fun ComposeSemanticsHost.titleCount(title: String) = unmergedTitles(title).size

    private fun ComposeSemanticsHost.largeTitle(title: String) = unmergedTitles(title).first { it.config.contains(SemanticsProperties.Heading) }

    private fun ComposeSemanticsHost.unmergedTitles(title: String) = unmergedNodes().filter { node ->
        node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == title } == true
    }

    private fun ComposeSemanticsHost.scrollToEnd() {
        val container = unmergedNodes().first { it.config.getOrNull(SemanticsActions.ScrollBy) != null }
        val range = container.config[SemanticsProperties.VerticalScrollAxisRange]
        container.config[SemanticsActions.ScrollBy].action?.invoke(0f, range.maxValue())
        settle()
    }
}
