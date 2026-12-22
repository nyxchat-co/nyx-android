package com.nyx.nyxchat.ui.platform

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** The height the window can use, which sheets take a fraction of. */
@Composable
fun screenHeight(): Dp = LocalConfiguration.current.screenHeightDp.dp
