package com.nyx.nyxchat.ui.call

import androidx.compose.runtime.Composable

/** The phone views a shared screen but does not capture one: the desktop draws the control that starts it. */
@Composable
@Suppress("UNUSED_PARAMETER")
internal fun ScreenShareControl(sharing: Boolean, onShare: (String?) -> Unit) = Unit
