package com.nyx.nyxchat.desktop.shell

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey

/** The modifier keys a test holds while it presses another; [Key] is a value class and cannot be a vararg. */
enum class Held(val key: Key) {
    CTRL(Key.CtrlLeft),
    META(Key.MetaLeft),
    SHIFT(Key.ShiftLeft),
    ALT(Key.AltLeft),
}

@OptIn(ExperimentalTestApi::class)
fun SemanticsNodeInteraction.press(key: Key, vararg held: Held) = performKeyInput {
    held.forEach { keyDown(it.key) }
    pressKey(key)
    held.reversed().forEach { keyUp(it.key) }
}
