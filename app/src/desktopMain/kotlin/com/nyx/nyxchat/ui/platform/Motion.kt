package com.nyx.nyxchat.ui.platform

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf

/** Whether the person asked the system for less motion; the window provides what the system says. */
val LocalSystemMotionReduced = compositionLocalOf { false }

/** The scale the phone's system keeps, as far as a desktop system has one: 0 while the person wants less motion, else 1. */
@Composable
fun rememberAnimatorDurationScale(): Float = if (LocalSystemMotionReduced.current) 0f else 1f
