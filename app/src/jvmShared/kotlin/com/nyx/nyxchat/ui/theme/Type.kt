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

import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import java.util.Locale

val Typography =
    Typography(
        // Display styles for large headings like "Chat better."
        displayLarge =
        TextStyle(
            fontFamily = BricolageGrotesque,
            fontWeight = FontWeight.Normal,
            fontSize = 48.sp,
            lineHeight = 56.sp,
            letterSpacing = (-2.4).sp,
        ),
        // Screen titles across onboarding and the settings tab ("Set up your pin code",
        // "Pick your display name", "Settings").
        displayMedium =
        TextStyle(
            fontFamily = BricolageGrotesque,
            fontWeight = FontWeight.Normal,
            fontSize = 36.sp,
            lineHeight = 40.sp,
            letterSpacing = (-1.8).sp,
        ),
        // Heading for logo text "Nyx"
        headlineLarge =
        TextStyle(
            fontFamily = BricolageGrotesque,
            fontWeight = FontWeight.Normal,
            fontSize = 35.sp,
            lineHeight = 42.sp,
            letterSpacing = 0.sp,
        ),
        // Button text "Set up"
        headlineMedium =
        TextStyle(
            fontFamily = BricolageGrotesque,
            fontWeight = FontWeight.Medium,
            fontSize = 28.sp,
            lineHeight = 36.sp,
            letterSpacing = (-1.4).sp,
        ),
        // Screen and modal titles ("Create a new group", "Group members")
        titleLarge =
        TextStyle(
            fontFamily = BricolageGrotesque,
            fontWeight = FontWeight.Normal,
            fontSize = 24.sp,
            lineHeight = 30.sp,
            letterSpacing = (-1.2).sp,
        ),
        // Row names, chat header name, list item titles
        titleMedium =
        TextStyle(
            fontFamily = BricolageGrotesque,
            fontWeight = FontWeight.Normal,
            fontSize = 16.sp,
            lineHeight = 20.sp,
            letterSpacing = (-0.8).sp,
        ),
        // Body text
        bodyLarge =
        TextStyle(
            fontFamily = Inter,
            fontWeight = FontWeight.Normal,
            fontSize = 16.sp,
            lineHeight = 24.sp,
            letterSpacing = 0.sp,
        ),
        // List secondary text — last message preview, member subtitle
        bodyMedium =
        TextStyle(
            fontFamily = Inter,
            fontWeight = FontWeight.Normal,
            fontSize = 14.sp,
            lineHeight = 20.sp,
            letterSpacing = 0.sp,
        ),
        // Captions — timestamps, header subtitle, inline error text
        bodySmall =
        TextStyle(
            fontFamily = Inter,
            fontWeight = FontWeight.Normal,
            fontSize = 12.sp,
            lineHeight = 20.sp,
            letterSpacing = 0.sp,
        ),
        // Screen subtitles sitting under a displayMedium title. Same family and size as
        // bodyLarge but tighter leading, which is what those screens have always used.
        titleSmall =
        TextStyle(
            fontFamily = Inter,
            fontWeight = FontWeight.Normal,
            fontSize = 16.sp,
            lineHeight = 20.sp,
            letterSpacing = 0.sp,
        ),
        // Status bar time
        labelLarge =
        TextStyle(
            fontFamily = FontFamily.Default,
            fontWeight = FontWeight.SemiBold,
            fontSize = 17.sp,
            lineHeight = 22.sp,
            letterSpacing = (-0.408).sp,
        ),
    )

/** One size for the composer and the bubble, so what is typed matches what is sent. */
val ChatTextSize = 14.5.sp

/**
 * Body text inside a chat message bubble.
 *
 * Deliberately not a Material slot. `titleMedium` carries the -0.8sp tracking that belongs to
 * *names*, and `bodyLarge` is Inter 16/24. Message bodies are Bricolage with no tracking, at
 * [ChatTextSize] so a message reads at the size it was typed at in the composer.
 */
val ChatMessageBody =
    TextStyle(
        fontFamily = BricolageGrotesque,
        fontWeight = FontWeight.Normal,
        fontSize = ChatTextSize,
        lineHeight = 19.sp,
        letterSpacing = 0.sp,
    )

val ButtonLabelLarge =
    TextStyle(
        fontFamily = BricolageGrotesque,
        fontWeight = FontWeight.Medium,
        fontSize = 28.sp,
        lineHeight = 36.sp,
        letterSpacing = (-1.4).sp,
    )

val ButtonLabelMedium =
    TextStyle(
        fontFamily = BricolageGrotesque,
        fontWeight = FontWeight.Medium,
        fontSize = 20.sp,
        lineHeight = 24.sp,
        letterSpacing = (-1).sp,
    )

val ButtonLabelSmall =
    TextStyle(
        fontFamily = BricolageGrotesque,
        fontWeight = FontWeight.Medium,
        fontSize = 16.sp,
        lineHeight = 20.sp,
        letterSpacing = (-0.8).sp,
    )

val ButtonLabelWindow =
    TextStyle(
        fontFamily = BricolageGrotesque,
        fontWeight = FontWeight.Medium,
        fontSize = 17.sp,
        lineHeight = 22.sp,
        letterSpacing = (-0.5).sp,
    )

val ButtonLabelMinSize = 14.sp

val ChipLabelMinSize = 11.sp

/**
 * Languages whose script the brand fonts lack and whose letters join or pack tightly, so negative tracking breaks them.
 * Hebrew is there under both codes: Android's `Locale.getLanguage` still reports the legacy "iw".
 */
private val UntrackedLanguages = setOf("ar", "fa", "ur", "he", "iw", "ja", "ko", "zh")

fun Locale.isTracked(): Boolean = language !in UntrackedLanguages

val LocalTracked = staticCompositionLocalOf { true }

/**
 * The negative tracking the titles are drawn with. Arabic joins its letters and the brand fonts
 * have no Arabic or CJK glyphs, so the system fallback draws them wider than the tight spacing
 * measured; the last letter of a heading then wrapped onto its own line. Those scripts get none.
 */
@Composable
@ReadOnlyComposable
fun tracked(spacing: TextUnit): TextUnit = if (LocalTracked.current) spacing else 0.sp

@Composable
@ReadOnlyComposable
fun TextStyle.tracked(): TextStyle = if (LocalTracked.current) this else copy(letterSpacing = 0.sp)

internal fun Typography.untracked(): Typography = copy(
    displayLarge = displayLarge.copy(letterSpacing = 0.sp),
    displayMedium = displayMedium.copy(letterSpacing = 0.sp),
    headlineMedium = headlineMedium.copy(letterSpacing = 0.sp),
    titleLarge = titleLarge.copy(letterSpacing = 0.sp),
    titleMedium = titleMedium.copy(letterSpacing = 0.sp),
    labelLarge = labelLarge.copy(letterSpacing = 0.sp),
)
