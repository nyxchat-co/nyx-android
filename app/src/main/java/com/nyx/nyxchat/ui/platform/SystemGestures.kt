package com.nyx.nyxchat.ui.platform

import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.ui.Modifier

/** Keeps the system's edge gestures (back) from taking a drag that starts on this element. */
fun Modifier.excludeSystemGestures(): Modifier = systemGestureExclusion()
