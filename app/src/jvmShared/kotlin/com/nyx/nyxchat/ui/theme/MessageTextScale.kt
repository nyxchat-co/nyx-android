package com.nyx.nyxchat.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.TextUnit
import com.nyx.nyxchat.domain.model.MessageTextSize

/** The size message text is drawn at; the activity provides the user's choice, and the picker its sample's. */
val LocalMessageTextSize = staticCompositionLocalOf { MessageTextSize.DEFAULT }

/** This style with its size and line height multiplied by [size]'s scale. */
internal fun TextStyle.scaledTo(size: MessageTextSize): TextStyle = copy(
    fontSize = fontSize * size.scale,
    lineHeight = lineHeight * size.scale,
)

/** [ChatMessageBody] at the chosen message text size. */
@Composable
@ReadOnlyComposable
fun chatMessageBody(): TextStyle = ChatMessageBody.scaledTo(LocalMessageTextSize.current)

/** [ChatTextSize] at the chosen message text size, for the composer. */
@Composable
@ReadOnlyComposable
fun chatTextSize(): TextUnit = ChatTextSize * LocalMessageTextSize.current.scale
