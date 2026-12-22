package com.nyx.nyxchat.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import org.jetbrains.skiko.SystemTheme
import org.jetbrains.skiko.currentSystemTheme

@Composable
fun ReadSystemConfiguration() {
    isSystemInDarkTheme()
}

fun systemIsDark(): Boolean = currentSystemTheme == SystemTheme.DARK
