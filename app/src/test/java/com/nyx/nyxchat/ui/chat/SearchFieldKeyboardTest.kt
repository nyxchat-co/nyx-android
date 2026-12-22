package com.nyx.nyxchat.ui.chat

import android.view.inputmethod.EditorInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.input.ImeAction
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.chat.components.ChatSearchHeader
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import com.nyx.nyxchat.ui.whistles.directory.DirectorySearchField
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What a thread's search field and the whistles directory's ask of the keyboard: the composer's
 * request, always, whatever the "Incognito keyboard" switch says (iOS closes the same two fields,
 * nyx-ios 8cf0017). Run on the real fields, through the input session the keyboard would open:
 * [EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING] set, autocorrect left off the input type, Search as
 * the action.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class SearchFieldKeyboardTest {

    @Test
    fun `the search options are the composer's two requests, with the Search action`() {
        val options = ComposerKeyboard.searchKeyboardOptions()

        assertEquals(false, options.autoCorrectEnabled)
        assertEquals(ImeAction.Search, options.imeAction)
        assertEquals(false, ComposerKeyboard.keyboardOptions(asksIncognito = true).autoCorrectEnabled)
    }

    @Test
    fun `a thread's search field asks the keyboard not to learn or autocorrect`() {
        ComposeSemanticsHost {
            MyApplicationTheme { ChatSearchHeader(query = "", onQueryChange = {}, onClose = {}) }
        }.use { host ->
            // The header takes focus itself when it appears
            val editorInfo = host.openInputSession()

            assertAsksForNoLearning(editorInfo)
        }
    }

    @Test
    fun `the directory's search field asks the keyboard not to learn or autocorrect`() {
        ComposeSemanticsHost {
            MyApplicationTheme { DirectorySearchField(query = "", onQueryChange = {}) }
        }.use { host ->
            val field = host.nodes().first { it.config.getOrNull(SemanticsActions.RequestFocus) != null }
            field.config[SemanticsActions.RequestFocus].action!!()
            host.settle()

            assertAsksForNoLearning(host.openInputSession())
        }
    }

    private fun assertAsksForNoLearning(editorInfo: EditorInfo) {
        assertTrue(
            "IME_FLAG_NO_PERSONALIZED_LEARNING is not set",
            editorInfo.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING != 0,
        )
        assertFalse(
            "the input type still asks for autocorrect",
            editorInfo.inputType and android.text.InputType.TYPE_TEXT_FLAG_AUTO_CORRECT != 0,
        )
        assertEquals(EditorInfo.IME_ACTION_SEARCH, editorInfo.imeOptions and EditorInfo.IME_MASK_ACTION)
    }

    /** The editor info of the input session the focused field starts, as the platform asks for it when the keyboard attaches. */
    private fun ComposeSemanticsHost.openInputSession(): EditorInfo {
        val editorInfo = EditorInfo()
        val connection = view.onCreateInputConnection(editorInfo)
        assertNotNull("the focused field started no input session", connection)
        return editorInfo
    }
}
