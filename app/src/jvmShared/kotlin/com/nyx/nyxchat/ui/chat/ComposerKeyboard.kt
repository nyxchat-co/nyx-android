package com.nyx.nyxchat.ui.chat

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction

/**
 * What the composer's text field asks of the keyboard, in one place so the field and its tests read
 * the same rule.
 *
 * Two requests, both needed, both a keyboard may ignore: `IME_FLAG_NO_PERSONALIZED_LEARNING`, which
 * keeps the text out of the keyboard's dictionary and history (Gboard's incognito flag), set by
 * `NoPersonalizedLearning`; and `autoCorrectEnabled = false`, a weaker hint some keyboards read
 * instead. The search fields of a thread and of the whistles directory hold the same two requests,
 * always ([searchKeyboardOptions]), and so do the fields for names ([nameKeyboardOptions]).
 */
internal object ComposerKeyboard {

    /**
     * Whether the composer asks for both. A whistle thread always does. A direct or group chat
     * does when the user turned on "Incognito keyboard" in Settings.
     */
    fun asksIncognito(isWhistle: Boolean, incognitoKeyboard: Boolean): Boolean = isWhistle || incognitoKeyboard

    /** The field's [KeyboardOptions]: no autocorrect when [asksIncognito], the keyboard's default otherwise. */
    fun keyboardOptions(asksIncognito: Boolean): KeyboardOptions = if (asksIncognito) KeyboardOptions(autoCorrectEnabled = false) else KeyboardOptions.Default

    /** The [KeyboardOptions] of a field for a name (display, group or contact name): the composer's request, always, and the Done action. */
    fun nameKeyboardOptions(): KeyboardOptions = keyboardOptions(asksIncognito = true).copy(imeAction = ImeAction.Done)

    /**
     * The [KeyboardOptions] of a search field of a conversation or of the organisation directory:
     * the composer's request when it asks for both, whatever the "Incognito keyboard" switch says,
     * and the Search action. What is searched for is as private as what is written. The field is
     * also wrapped in `NoPersonalizedLearning`, which sets the flag these options do not.
     */
    fun searchKeyboardOptions(): KeyboardOptions = keyboardOptions(asksIncognito = true).copy(imeAction = ImeAction.Search)
}
