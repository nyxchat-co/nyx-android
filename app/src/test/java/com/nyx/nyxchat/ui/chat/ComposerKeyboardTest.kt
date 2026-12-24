package com.nyx.nyxchat.ui.chat

import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import com.nyx.nyxchat.architecture.LayerSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What the composers ask of the keyboard: a whistle always asks it not to learn and not to
 * autocorrect; a direct or group chat only when the "Incognito keyboard" switch is on.
 */
class ComposerKeyboardTest {

    @Test
    fun `should always ask in a whistle, switch on or off`() {
        assertTrue(ComposerKeyboard.asksIncognito(isWhistle = true, incognitoKeyboard = false))
        assertTrue(ComposerKeyboard.asksIncognito(isWhistle = true, incognitoKeyboard = true))
    }

    @Test
    fun `should ask in an ordinary chat only when the switch is on`() {
        assertTrue(ComposerKeyboard.asksIncognito(isWhistle = false, incognitoKeyboard = true))
        assertFalse(ComposerKeyboard.asksIncognito(isWhistle = false, incognitoKeyboard = false))
    }

    @Test
    fun `should turn autocorrect off exactly when it asks`() {
        assertEquals(false, ComposerKeyboard.keyboardOptions(asksIncognito = true).autoCorrectEnabled)
        assertNotEquals(false, ComposerKeyboard.keyboardOptions(asksIncognito = false).autoCorrectEnabled)
        assertEquals(ImeAction.Unspecified, ComposerKeyboard.keyboardOptions(asksIncognito = false).imeAction)
    }

    @Test
    fun `should start sentences with a capital in messages and names, not in codes or searches`() {
        val sentences = KeyboardCapitalization.Sentences
        assertEquals(sentences, ComposerKeyboard.keyboardOptions(asksIncognito = false).capitalization)
        assertEquals(sentences, ComposerKeyboard.keyboardOptions(asksIncognito = true).capitalization)
        assertEquals(sentences, ComposerKeyboard.nameKeyboardOptions().capitalization)
        assertNotEquals(sentences, ComposerKeyboard.codeKeyboardOptions().capitalization)
        assertNotEquals(sentences, ComposerKeyboard.searchKeyboardOptions().capitalization)
    }

    @Test
    fun `should wire the chat composer field to the rule, and leave the whistle composer always flagged`() {
        val chat = LayerSources.blankComments(LayerSources.file("ui/chat/ChatComposerBar.kt").readText())
        val start = LayerSources.blankComments(LayerSources.file("ui/whistles/start/StartWhistleScreen.kt").readText())

        assertTrue(chat.contains("ComposerKeyboard.asksIncognito(isWhistle, incognitoKeyboard)"))
        assertTrue(chat.contains("NoPersonalizedLearning(enabled = asksIncognito)"))
        assertTrue(chat.contains("keyboardOptions = ComposerKeyboard.keyboardOptions(asksIncognito)"))
        assertTrue("the first-message composer has no switch", Regex("""NoPersonalizedLearning\s*\{""").containsMatchIn(start))
        assertTrue(start.contains("autoCorrectEnabled = false"))
    }

    @Test
    fun `should ask for no autocorrect and the Done action in a name field whatever the switch says`() {
        assertEquals(false, ComposerKeyboard.nameKeyboardOptions().autoCorrectEnabled)
        assertEquals(ImeAction.Done, ComposerKeyboard.nameKeyboardOptions().imeAction)
    }
}
