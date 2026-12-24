package com.nyx.nyxchat.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver

/**
 * Every colour the app draws that the Material colour scheme has no slot for, in one dark and one
 * light palette ([NyxDarkColors], [NyxLightColors]). UI code reads them as `NyxTheme.colors.x` and
 * never spells a colour itself: a literal colour is dark-only by construction.
 *
 * The dark values are the colours the app was drawn with before there was a light mode, so the dark
 * palette looks as it always did; the light one keeps the same hues and gives each token the role it
 * has in the dark one (`NyxColorsTest` checks both against their contrast and against the old values).
 *
 * Names are roles, not hues:
 *  - [content] is whatever reads on [background]: text, icons, and, at a low alpha, the faint fills
 *    and hairlines of the glass surfaces. [onContent] reads on a [content]-coloured fill (the white
 *    pill of a glass button), so the pair swaps with the palette.
 *  - the tokens named for a fixed fill ([onPastel], [onSolid], [onMedia], [onAvatar]) stay one
 *    colour in both palettes, because the fill they sit on does.
 */
@Immutable
class NyxColors(
    val isDark: Boolean,
    /** The window behind everything. */
    val background: Color,
    /** Text, icons and borders on [background]. */
    val content: Color,
    /** Supporting text on [background]. */
    val contentSecondary: Color,
    /** Hints, placeholders and the like: the weakest text that still reads. */
    val contentHint: Color,
    /** Text and glyphs on a [content]-coloured fill. */
    val onContent: Color,
    /** The solid accent, for text, icons and tints that cannot take a gradient. */
    val accent: Color,
    /**
     * The accent fill: the glass button's ring, the own bubbles, the badges. A translucent
     * blue gradient over [background], so [content] reads on it in both palettes.
     */
    val accentStops: List<Color>,
    /** The hairline round a glass element: a highlight in the dark palette, a shade in the light one. */
    val glassRimStops: List<Color>,
    /** What dims the screen behind a modal. */
    val scrim: Color,
    /** The frosted card of a bottom sheet or a modal. */
    val sheetGlass: Color,
    /** The frosted card of the delete confirmation. */
    val sheetGlassStrong: Color,
    /** The floating bar of a selection (messages, chats). */
    val actionBar: Color,
    /** The fill of an avatar that has no picture. */
    val placeholder: Color,
    /** The thin line inside the edge of a picture, so a picture close to the background keeps its shape. */
    val photoHairline: Color,
    /** Inline form errors and destructive glyphs. */
    val errorText: Color,
    /** The destructive action and the warning of a device that cannot be trusted. */
    val danger: Color,
    /** The error line of the welcome screen. */
    val errorTextSoft: Color,
    /** "This person is online" and the member count of a group header. */
    val onlineGreen: Color,
    /** The mint that marks a group, not a person. */
    val groupAccent: Color,
    /** The solid fills of the invitation modals, which carry [onPastel] text. */
    val pastelBlue: Color,
    val onPastel: Color,
    /** An empty cell of the PIN pad. */
    val pinIdle: Color,
    val bannerError: Color,
    val bannerWarning: Color,
    val bannerUpdate: Color,
    /** Text on a solid saturated fill ([bannerUpdate]); white in both palettes. */
    val onSolid: Color,
    /** The soft glow behind the welcome and sign-in screens. */
    val mist: Color,
    /** The three stops of the glow round a confirmation check; the last is its lightest blue. */
    val glowStops: List<Color>,
    /**
     * The sixteen gradients an avatar without a picture picks from, the same in both palettes: the
     * colours of a pair follow each other, start then end, so pair `i` is entries `2i` and `2i + 1`.
     * [onAvatar] reads on the whole of every pair.
     */
    val avatarPalette: List<Color>,
    /** The initials on an avatar's gradient: white, whatever the palette. */
    val onAvatar: Color,
    /** Under the time on a picture, and the text on it: fixed, whatever the palette, since a photo is. */
    val mediaScrim: Color,
    val onMedia: Color,
    /** The drop shadow of a key of the PIN pad; the light palette has none. */
    val shadow: Color,
    /** The white a scanner needs behind a code. */
    val paper: Color,
) {
    /** [accentStops] as one diagonal gradient. */
    val accentBrush: Brush = diagonal(accentStops)

    /** [color] at [alpha] laid over [background] as one opaque colour: what a translucent fill looks like there, solid. */
    fun solid(color: Color, alpha: Float): Color = color.copy(alpha = alpha).compositeOver(background)

    /** [accentStops] laid over [background] as one opaque diagonal gradient; [strength] scales their alpha. */
    fun accentSolid(strength: Float = 1f): Brush = diagonal(accentStops.map { it.copy(alpha = it.alpha * strength).compositeOver(background) })

    /** [glassRimStops] as one diagonal gradient. */
    val glassRim: Brush = diagonal(glassRimStops)

    private companion object {
        fun diagonal(stops: List<Color>): Brush = Brush.linearGradient(
            colors = stops,
            start = Offset.Zero,
            end = Offset(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY),
        )
    }
}

internal val Ink = Color(0xFF090C10)
private val AvatarFills = listOf(
    Color(0xFF4A6FB0),
    Color(0xFF2F4087),
    Color(0xFF7B5CBF),
    Color(0xFF3B2C6B),
    Color(0xFF536AC2),
    Color(0xFF522E41),
    Color(0xFF288090),
    Color(0xFF1D3A5C),
    Color(0xFFB24F68),
    Color(0xFF552F3D),
    Color(0xFFAF5F35),
    Color(0xFF5A2A36),
    Color(0xFF4D796B),
    Color(0xFF2E4152),
    Color(0xFFA24C94),
    Color(0xFF43285E),
    Color(0xFF846C45),
    Color(0xFF553D2F),
    Color(0xFF2E8560),
    Color(0xFF1B4348),
    Color(0xFF62774B),
    Color(0xFF34594D),
    Color(0xFF8C7120),
    Color(0xFF4F3A1C),
    Color(0xFF91637A),
    Color(0xFF2F3D55),
    Color(0xFF6E737C),
    Color(0xFF33373F),
    Color(0xFF5B7389),
    Color(0xFF3D5C93),
    Color(0xFF5A7F22),
    Color(0xFF2A4A1C),
)
private val GlowStops = listOf(Color(0xFF80AAFF), Color(0xFF85A5FF), Color(0xFF80B4FF))

val NyxDarkColors = NyxColors(
    isDark = true,
    background = Ink,
    content = Color(0xFFFFFFFF),
    contentSecondary = Color(0xFFFFFFFF).copy(alpha = 0.75f),
    contentHint = Color(0xFFFFFFFF).copy(alpha = 0.5f),
    onContent = Ink,
    accent = Color(0xFF80AAFF),
    accentStops = listOf(Color(0x4080AAFF), Color(0x4085A5FF), Color(0x408CB6FF)),
    glassRimStops = listOf(
        Color(0xFFFFFFFF).copy(alpha = 0.4f),
        Color(0xFFFFFFFF).copy(alpha = 0.1f),
        Color(0xFFFFFFFF).copy(alpha = 0.0f),
        Color(0xFFFFFFFF).copy(alpha = 0.15f),
    ),
    scrim = Color(0x80090C10),
    sheetGlass = Color(0x80121821),
    sheetGlassStrong = Color(0x801C2531),
    actionBar = Color(0xF2121821),
    placeholder = Color(0xFF2A2D3A),
    photoHairline = Color(0xFFFFFFFF).copy(alpha = 0.25f),
    errorText = Color(0xFFEF4444),
    danger = Color(0xFFE22B1F),
    errorTextSoft = Color(0xFFFF8A80),
    onlineGreen = Color(0xFF84D25D),
    groupAccent = Color(0xFF85FFB0),
    pastelBlue = Color(0xFF85ADFF),
    onPastel = Ink,
    pinIdle = Color(0xFF4B5563),
    bannerError = Color(0x40D96463),
    bannerWarning = Color(0x40FFC107),
    bannerUpdate = Color(0xFF2F5BD9),
    onSolid = Color(0xFFFFFFFF),
    mist = Color(0xFF80AAFF),
    glowStops = GlowStops,
    avatarPalette = AvatarFills,
    onAvatar = Color(0xFFFFFFFF),
    mediaScrim = Color(0xFF000000),
    onMedia = Color(0xFFFFFFFF),
    shadow = Color(0xFF000000),
    paper = Color(0xFFFFFFFF),
)

val NyxLightColors = NyxColors(
    isDark = false,
    background = Color(0xFFF7F8FC),
    content = Ink,
    contentSecondary = Ink.copy(alpha = 0.75f),
    contentHint = Ink.copy(alpha = 0.62f),
    onContent = Color(0xFFFFFFFF),
    accent = Color(0xFF2F5BD9),
    accentStops = listOf(Color(0x6680AAFF), Color(0x6685A5FF), Color(0x668CB6FF)),
    glassRimStops = listOf(
        Ink.copy(alpha = 0.18f),
        Ink.copy(alpha = 0.05f),
        Ink.copy(alpha = 0.0f),
        Ink.copy(alpha = 0.08f),
    ),
    scrim = Color(0x80090C10),
    sheetGlass = Color(0xB3FFFFFF),
    sheetGlassStrong = Color(0xB3FFFFFF),
    actionBar = Color(0xF2FFFFFF),
    placeholder = Color(0xFFDDE2EE),
    photoHairline = Ink.copy(alpha = 0.18f),
    errorText = Color(0xFFC62828),
    danger = Color(0xFFC62828),
    errorTextSoft = Color(0xFFC62828),
    onlineGreen = Color(0xFF2E7D32),
    groupAccent = Color(0xFF15803D),
    pastelBlue = Color(0xFF85ADFF),
    onPastel = Ink,
    pinIdle = Color(0xFF6B7280),
    bannerError = Color(0x40D96463),
    bannerWarning = Color(0x40FFC107),
    bannerUpdate = Color(0xFF2F5BD9),
    onSolid = Color(0xFFFFFFFF),
    mist = Color(0xFF80AAFF),
    glowStops = GlowStops,
    avatarPalette = AvatarFills,
    onAvatar = Color(0xFFFFFFFF),
    mediaScrim = Color(0xFF000000),
    onMedia = Color(0xFFFFFFFF),
    shadow = Color.Transparent,
    paper = Color(0xFFFFFFFF),
)

/** The palette in force. Dark until a theme says otherwise, so a composable shown without one still reads. */
val LocalNyxColors = staticCompositionLocalOf { NyxDarkColors }

/** Where UI code reads the palette: `NyxTheme.colors.content`. */
object NyxTheme {
    val colors: NyxColors
        @Composable
        @ReadOnlyComposable
        get() = LocalNyxColors.current
}
