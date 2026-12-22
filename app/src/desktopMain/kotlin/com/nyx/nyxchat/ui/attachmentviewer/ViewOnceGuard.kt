package com.nyx.nyxchat.ui.attachmentviewer

import androidx.compose.runtime.Composable

/** Nothing to guard on a desktop window: where it cannot be kept out of a capture the viewer refuses a view-once item ([ViewOnceCapture]), and where it can the window is excluded for good. */
@Composable
@Suppress("UNUSED_PARAMETER")
internal fun ViewOnceGuard(viewOnce: Boolean, onStopped: () -> Unit) = Unit
