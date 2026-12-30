package com.nyx.nyxchat.ui.window

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.ui.whistles.components.LocalWindowStripGutter

/** The strips [content] draws stand over a desktop window, not over a phone's screen, with [gutter] left free at their sides. */
@Composable
fun WindowStrips(gutter: Dp = 16.dp, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalWindowStripGutter provides gutter, content = content)
}
