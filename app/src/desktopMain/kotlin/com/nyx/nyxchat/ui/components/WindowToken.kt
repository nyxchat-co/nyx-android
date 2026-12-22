package com.nyx.nyxchat.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalWindowInfo

@Composable
internal fun windowToken(): Any = LocalWindowInfo.current
