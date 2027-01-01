package com.nyx.nyxchat.ui.components

import androidx.compose.ui.Modifier
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.hazeEffect

private val NoTintOrNoise = HazeStyle(tints = emptyList(), noiseFactor = 0f)

internal fun Modifier.backdropBlur(state: HazeState): Modifier = hazeEffect(state, NoTintOrNoise)
