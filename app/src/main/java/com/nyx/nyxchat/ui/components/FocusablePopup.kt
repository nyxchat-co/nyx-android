package com.nyx.nyxchat.ui.components

import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.window.SecureFlagPolicy

/** A popup that takes focus and shows in a window that screenshots are barred from, as its owner's window does. */
internal fun focusablePopupProperties() = PopupProperties(focusable = true, securePolicy = SecureFlagPolicy.Inherit)
