package com.nyx.nyxchat.resources

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.LayoutDirection
import java.awt.ComponentOrientation
import java.util.Locale

val LocalResourceLocale = staticCompositionLocalOf { Locale.getDefault() }

/** The way [locale] is written. Compose takes the system language's, which need not be the app's. */
fun layoutDirectionOf(locale: Locale): LayoutDirection = if (ComponentOrientation.getOrientation(locale).isLeftToRight) LayoutDirection.Ltr else LayoutDirection.Rtl
