/*
 * Copyright (C) 2022 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * Modifications Copyright (C) 2025-2026 Nyx Chat D.O.O., under the GNU AGPL version 3
 */

package com.nyx.nyxchat.ui.theme

import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import com.nyx.nyxchat.domain.model.ThemeMode
import com.nyx.nyxchat.ui.components.SELECTED_ROW_ALPHA
import com.nyx.nyxchat.ui.platform.currentLocale
import dev.chrisbanes.haze.HazeDefaults
import dev.chrisbanes.haze.HazeStyle
import dev.chrisbanes.haze.LocalHazeStyle

/**
 * The Material colour scheme drawn wholly from [NyxColors]: every role is set, so a Material
 * component that reads one a screen never names gets a Nyx colour, never the baseline purple.
 */
private fun NyxColors.materialScheme(): ColorScheme {
    val container = solid(content, 0.08f)
    val errorContainer = solid(errorText, 0.2f)
    val tintedContainer = solid(accent, 0.2f)
    return ColorScheme(
        primary = accent,
        onPrimary = onContent,
        primaryContainer = tintedContainer,
        onPrimaryContainer = content,
        inversePrimary = accent,
        secondary = contentSecondary,
        onSecondary = onContent,
        secondaryContainer = container,
        onSecondaryContainer = content,
        tertiary = accent,
        onTertiary = onContent,
        tertiaryContainer = tintedContainer,
        onTertiaryContainer = content,
        background = background,
        onBackground = content,
        surface = background,
        onSurface = content,
        surfaceVariant = container,
        onSurfaceVariant = contentSecondary,
        surfaceTint = background,
        inverseSurface = content,
        inverseOnSurface = onContent,
        error = errorText,
        onError = onContent,
        errorContainer = errorContainer,
        onErrorContainer = errorTextSoft,
        outline = contentHint,
        outlineVariant = solid(content, 0.2f),
        scrim = Ink,
        surfaceBright = solid(content, 0.1f),
        surfaceDim = background,
        surfaceContainerLowest = background,
        surfaceContainerLow = solid(content, 0.04f),
        surfaceContainer = solid(content, 0.06f),
        surfaceContainerHigh = container,
        surfaceContainerHighest = solid(content, 0.1f),
    )
}

private const val SELECTION_ALPHA = 0.3f

/**
 * Draws [content] in the palette [themeMode] names: the Material colour scheme and the app's own
 * [NyxColors] together, so a change of mode recomposes everything under it and nothing restarts.
 * What is not Compose (the window background, the system bars) is moved by [ApplyWindowTheme],
 * which the activity places around the theme.
 */
@Composable
fun MyApplicationTheme(
    themeMode: ThemeMode = ThemeMode.DEFAULT,
    content: @Composable () -> Unit,
) {
    // Read so the palette is asked for again when the configuration changes (the phone's own switch)
    ReadSystemConfiguration()
    val nyxColors = nyxColorsFor(themeMode)
    val tracked = currentLocale().isTracked()

    // Haze draws its blur over the sharp content, so every glass needs the opaque screen colour
    // under it. Haze takes the radius from here last and has no default of its own after it.
    val glass = remember(nyxColors.background) {
        HazeStyle(backgroundColor = nyxColors.background, tints = emptyList(), blurRadius = HazeDefaults.blurRadius, noiseFactor = 0f)
    }
    // Handles and the selected run take the content colour, where Material would use the accent
    val selection = remember(nyxColors.content) {
        TextSelectionColors(handleColor = nyxColors.content, backgroundColor = nyxColors.content.copy(alpha = SELECTION_ALPHA))
    }
    CompositionLocalProvider(LocalNyxColors provides nyxColors, LocalHazeStyle provides glass, LocalTextSelectionColors provides selection, LocalTracked provides tracked) {
        MaterialTheme(
            colorScheme = remember(nyxColors) { nyxColors.materialScheme() },
            typography = if (tracked) Typography else remember { Typography.untracked() },
        ) {
            CompositionLocalProvider(
                LocalIndication provides platformIndication(nyxColors.content.copy(alpha = SELECTED_ROW_ALPHA / 2)),
                LocalRippleConfiguration provides null,
                content = content,
            )
        }
    }
}

/** Press and hover draw nothing: the grey state layer is gone app-wide, our own press visuals stay. */
internal object NoIndication : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode = object : Modifier.Node(), DrawModifierNode {
        override fun ContentDrawScope.draw() = drawContent()
    }

    override fun equals(other: Any?) = other === this

    override fun hashCode() = -1
}

/**
 * The palette [mode] draws in. [ThemeMode.SYSTEM] asks the phone: its own setting, read from the
 * system's resources, not the activity's, because [NightMode] makes the activity's configuration
 * say what the user chose in Nyx, which is not the phone's setting.
 */
fun nyxColorsFor(mode: ThemeMode): NyxColors = if (mode.isDark(systemIsDark())) NyxDarkColors else NyxLightColors
