package com.nyx.nyxchat.ui.chat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.runComposeUiTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class ComposerKeysTest {
    private class Composer(text: String, val canSend: Boolean = true) {
        val field = TextFieldState(text)
        var sent = 0
        var editLast = 0
    }

    private fun composer(text: String, canSend: Boolean = true, body: ComposeUiTest.(Composer, SemanticsNodeInteraction) -> Unit) = runComposeUiTest {
        val composer = Composer(text, canSend)
        setContent {
            Box {
                BasicTextField(
                    state = composer.field,
                    modifier = Modifier.testTag(FIELD).composerKeys(composer.field, composer.canSend, { composer.sent++ }, { composer.editLast++ }),
                )
            }
        }
        val field = onNodeWithTag(FIELD)
        field.requestFocus()
        body(composer, field)
    }

    private fun SemanticsNodeInteraction.press(key: Key, shift: Boolean = false, control: Boolean = false) = performKeyInput {
        if (shift) keyDown(Key.ShiftLeft)
        if (control) keyDown(Key.CtrlLeft)
        pressKey(key)
        if (control) keyUp(Key.CtrlLeft)
        if (shift) keyUp(Key.ShiftLeft)
    }

    @Test
    fun `Enter sends and leaves the text as it is`() = composer("hello") { composer, field ->
        field.press(Key.Enter)

        assertEquals(1, composer.sent)
        assertEquals("hello", composer.field.text.toString())
    }

    @Test
    fun `Shift+Enter breaks the line at the cursor and sends nothing`() = composer("hello") { composer, field ->
        field.press(Key.Enter, shift = true)

        assertEquals(0, composer.sent)
        assertEquals("hello\n", composer.field.text.toString())
        assertEquals(6, composer.field.selection.start)
    }

    @Test
    fun `Enter in a draft that cannot be sent sends nothing and adds no line`() = composer("hello", canSend = false) { composer, field ->
        field.press(Key.Enter)

        assertEquals(0, composer.sent)
        assertEquals("hello", composer.field.text.toString())
    }

    @Test
    fun `Up in an empty composer edits the last message`() = composer("") { composer, field ->
        field.press(Key.DirectionUp)

        assertEquals(1, composer.editLast)
    }

    @Test
    fun `Up in a composer with text moves the cursor and edits nothing`() = composer("hello") { composer, field ->
        field.press(Key.DirectionUp)

        assertEquals(0, composer.editLast)
    }

    @Test
    fun `Enter with a command key held is left to the field`() = composer("hello") { composer, field ->
        field.press(Key.Enter, control = true)

        assertEquals(0, composer.sent)
    }

    @Test
    fun `an input method composing text keeps its Enter`() {
        assertEquals(ComposerKey.UNHANDLED, composerKey(Key.Enter, shift = false, otherModifier = false, composing = true, empty = false))
        assertEquals(ComposerKey.UNHANDLED, composerKey(Key.Enter, shift = true, otherModifier = false, composing = true, empty = false))
        assertEquals(ComposerKey.UNHANDLED, composerKey(Key.DirectionUp, shift = false, otherModifier = false, composing = true, empty = true))
    }

    @Test
    fun `the keys of a finished composition act again`() {
        assertEquals(ComposerKey.SEND, composerKey(Key.Enter, shift = false, otherModifier = false, composing = false, empty = false))
        assertEquals(ComposerKey.SEND, composerKey(Key.NumPadEnter, shift = false, otherModifier = false, composing = false, empty = false))
        assertEquals(ComposerKey.NEW_LINE, composerKey(Key.Enter, shift = true, otherModifier = false, composing = false, empty = false))
        assertEquals(ComposerKey.EDIT_LAST, composerKey(Key.DirectionUp, shift = false, otherModifier = false, composing = false, empty = true))
        assertEquals(ComposerKey.UNHANDLED, composerKey(Key.DirectionUp, shift = false, otherModifier = false, composing = false, empty = false))
    }

    private companion object {
        const val FIELD = "field"
    }
}
