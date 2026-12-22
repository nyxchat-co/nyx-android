package com.nyx.nyxchat.ui.platform

import androidx.compose.runtime.Composable

/** Escape closes this while it is enabled; Android has no such key, and its Back keeps the behaviour it had. */
@Composable
@Suppress("UNUSED_PARAMETER")
fun EscapeHandler(enabled: Boolean, onEscape: () -> Unit) = Unit
