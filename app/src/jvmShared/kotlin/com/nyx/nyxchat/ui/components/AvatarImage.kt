package com.nyx.nyxchat.ui.components

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.domain.model.AvatarRef
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.NyxTheme

/**
 * Reusable avatar image component with smart fallback strategy:
 * 1. A profile picture the chat holds ([avatar]), or an image URL (if available)
 * 2. Initials from the seed
 *
 * Both sit in an [AvatarTile]; a picture gets its hairline, initials do not.
 *
 * @param modifier applied to the outer tile, before its own size and clip.
 */
@Composable
fun AvatarImage(
    seed: String,
    modifier: Modifier = Modifier,
    imageUrl: String? = null,
    avatar: AvatarRef? = null,
    size: Dp = 48.dp,
    cornerRadius: Dp = 15.dp,
    contentDescription: String? = null,
) {
    val image: Any? = avatar ?: imageUrl?.takeIf { it.isNotBlank() }
    var avatarState by remember(seed, image) {
        mutableStateOf(if (image == null) AvatarState.Initials else AvatarState.Photo)
    }

    AvatarTile(
        size = size,
        cornerRadius = cornerRadius,
        modifier = modifier,
        photo = avatarState == AvatarState.Photo,
    ) {
        when (avatarState) {
            AvatarState.Photo -> AvatarPhoto(
                model = image,
                contentDescription = contentDescription,
                onError = { avatarState = AvatarState.Initials },
            )

            AvatarState.Initials -> Text(
                text = getInitials(seed),
                fontSize = (size.value * 0.4f).sp,
                color = NyxTheme.colors.onContent,
                fontFamily = BricolageGrotesque,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** What an avatar draws: the photo while it loads, the initials when there is none or it fails. */
private enum class AvatarState { Photo, Initials }

// Helper functions for avatar generation
private fun getInitials(displayName: String): String {
    if (displayName.isBlank()) return "?"

    val words = displayName.trim().split("\\s+".toRegex())

    return when {
        words.size == 1 -> {
            // One word - get first letter only
            val letter = getFirstLetter(words[0])
            letter.ifEmpty { "?" }
        }
        words.size >= 2 -> {
            // Two or more words - first letter from first two words that have letters
            val lettersFound = mutableListOf<String>()

            for (word in words) {
                val letter = getFirstLetter(word)
                if (letter.isNotEmpty()) {
                    lettersFound.add(letter)
                    if (lettersFound.size == 2) break
                }
            }

            when (lettersFound.size) {
                2 -> lettersFound.joinToString("")
                1 -> lettersFound[0]
                else -> "?"
            }
        }
        else -> "?"
    }
}

private fun getFirstLetter(word: String): String {
    if (word.isEmpty()) return ""

    // Only look for actual letters (no numbers, emojis, symbols, etc.)
    for (char in word) {
        if (char.isLetter()) {
            return char.uppercase()
        }
    }

    // No letters found in this word
    return ""
}
