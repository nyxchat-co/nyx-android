package com.nyx.nyxchat.ui.security

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf

val LocalScreenSecurity = staticCompositionLocalOf { true }

@Composable
fun ProtectedSurface(hidesFromAccessibility: Boolean = false) = Unit

@Composable
fun SecureDialogWindow() = Unit
