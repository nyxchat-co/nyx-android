package com.nyx.nyxchat.utils

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext

typealias PlatformContext = android.content.Context

@Composable
fun rememberPlatformContext(): PlatformContext = LocalContext.current
