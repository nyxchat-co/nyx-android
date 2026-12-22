package com.nyx.nyxchat.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalView

@Composable
internal fun windowToken(): Any = LocalView.current
