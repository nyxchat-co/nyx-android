package com.nyx.nyxchat.ui.attachmentviewer

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** An open video as the viewer sees it: the surface it draws on is the platform's own. */
interface VideoSurface {
    @Composable
    fun Draw(modifier: Modifier)
}
