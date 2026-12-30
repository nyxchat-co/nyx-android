package com.nyx.nyxchat.ui.chat.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.chat.LocalChatLook
import com.nyx.nyxchat.ui.chat.chatSurface
import com.nyx.nyxchat.ui.components.glassFill
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.platform.inAppScript
import com.nyx.nyxchat.ui.theme.Dimensions
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

// The rows of a chat that are no message: system lines, the encryption notice and the date
// separator, with the time and date formats.

/**
 * System message component for encryption notice and the call rows; a row that can be acted on, such as a group call that is
 * on, passes [onClick] and says what it does in [onClickLabel]. A [strong] row is drawn at full strength, as the
 * missed call is.
 */
@Composable
fun SystemMessageItem(
    message: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
    strong: Boolean = false,
) {
    val shape = RoundedCornerShape(Dimensions.cornerRadiusXLarge)
    val look = LocalChatLook.current
    val textAlpha = if (strong) 1f else look.metaAlpha
    Box(
        modifier = modifier
            .fillMaxWidth()
            .then(if (look.linesInPills) Modifier.wrapContentWidth() else Modifier)
            .padding(horizontal = look.gutter)
            .background(color = chatSurface(), shape = shape)
            .then(if (onClick != null) Modifier.clip(shape).clickable(onClickLabel = onClickLabel, role = Role.Button, onClick = onClick) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        val annotatedText = buildAnnotatedString {
            appendInlineContent("lock", "[lock]")
            append(" ")
            append(message)
        }

        val lockGlyphSize = MaterialTheme.typography.bodySmall.fontSize
        val inlineContent = mapOf(
            Pair(
                "lock",
                InlineTextContent(
                    Placeholder(
                        width = lockGlyphSize,
                        height = lockGlyphSize,
                        placeholderVerticalAlign = PlaceholderVerticalAlign.Center,
                    ),
                ) {
                    NyxIcon(
                        glyph = NyxIcons.Lock,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurface.copy(alpha = textAlpha),
                        modifier = Modifier.size(Dimensions.iconSizeInline),
                    )
                },
            ),
        )

        Text(
            text = annotatedText,
            inlineContent = inlineContent,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = textAlpha),
            textAlign = TextAlign.Center,
            modifier = Modifier
                // A screen reader speaks the text the inline lock stands for, "[lock]", ahead of
                // the message; it reads the message alone.
                .clearAndSetSemantics { text = AnnotatedString(message) }
                .padding(
                    horizontal = if (look.linesInPills) DATE_PILL_HORIZONTAL_PADDING else Dimensions.messageSystemHorizontalPadding,
                    vertical = if (look.linesInPills) Dimensions.spacingXSmall else Dimensions.spacingMedium,
                ),
        )
    }
}

/**
 * A line about the chat itself between messages, such as a change of the disappearing-messages
 * timer: centred small text with no bubble and no lock, which belongs to the encryption notice alone.
 * A line that names a message passes [onClick], which goes to it.
 */
@Composable
fun SystemLineItem(text: String, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    val look = LocalChatLook.current
    val click = if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = look.metaAlpha),
        textAlign = TextAlign.Center,
        modifier = if (look.linesInPills) {
            val shape = RoundedCornerShape(Dimensions.cornerRadiusXLarge)
            modifier
                .fillMaxWidth()
                .wrapContentWidth()
                .padding(horizontal = look.gutter, vertical = Dimensions.spacingXSmall)
                .background(chatSurface(), shape)
                .clip(shape)
                .then(click)
                .padding(horizontal = DATE_PILL_HORIZONTAL_PADDING, vertical = Dimensions.spacingXSmall)
        } else {
            modifier
                .fillMaxWidth()
                .then(click)
                .padding(horizontal = Dimensions.messageSystemHorizontalPadding, vertical = Dimensions.spacingMedium)
        },
    )
}

/**
 * The end-to-end encryption notice that opens every conversation: a one-to-one chat, a group or a
 * whistle thread. Centred, with a lock before the text, as [SystemMessageItem] draws it.
 */
@Composable
fun EncryptionNoticeItem(modifier: Modifier = Modifier) {
    SystemMessageItem(message = stringResource(R.string.chat_encryption_notice), modifier = modifier)
}

/**
 * Date separator component
 *
 * @param date A key from [formatMessageDate]: either one of the relative-day sentinels, or an
 *   already-formatted absolute date.
 */
@Composable
fun DateSeparator(
    date: String,
    modifier: Modifier = Modifier,
) {
    val label = when (date) {
        TODAY_KEY -> stringResource(R.string.chat_date_today)
        YESTERDAY_KEY -> stringResource(R.string.chat_date_yesterday)
        else -> date
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = Dimensions.messageGroupSpacing),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = LocalChatLook.current.metaAlpha),
            textAlign = TextAlign.Center,
            modifier = Modifier.solidDatePill(),
        )
    }
}

/** The glass pill of the floating date. */
@Composable
internal fun Modifier.datePill(): Modifier = this
    .glassFill(CircleShape)
    .padding(horizontal = DATE_PILL_HORIZONTAL_PADDING, vertical = Dimensions.spacingXSmall)

/** The in-list date separator: the shape of [datePill], solid so the wallpaper does not show through. */
@Composable
private fun Modifier.solidDatePill(): Modifier = this
    .background(chatSurface(), CircleShape)
    .padding(horizontal = DATE_PILL_HORIZONTAL_PADDING, vertical = Dimensions.spacingXSmall)

private val DATE_PILL_HORIZONTAL_PADDING = 12.dp

/**
 * Format message timestamp for display
 */
internal fun formatMessageTime(timestamp: Long): String {
    val calendar = Calendar.getInstance()
    calendar.timeInMillis = timestamp

    val formatter = SimpleDateFormat("HH:mm", Locale.getDefault())
    return formatter.format(calendar.time)
}

/**
 * Format date for date separator
 */
fun formatMessageDate(timestamp: Long): String {
    val calendar = Calendar.getInstance()
    calendar.timeInMillis = timestamp

    val now = Calendar.getInstance()

    return when {
        isSameDay(calendar, now) -> TODAY_KEY
        isYesterday(calendar, now) -> YESTERDAY_KEY
        else -> {
            // A date of another year says the year, so the same day of two years reads as two days
            val pattern = if (calendar.get(Calendar.YEAR) == now.get(Calendar.YEAR)) "MMM dd" else "MMM dd, yyyy"
            SimpleDateFormat(pattern, Locale.getDefault().inAppScript()).format(calendar.time)
        }
    }
}

/**
 * Sentinels returned by [formatMessageDate] for the two relative days.
 *
 * They are grouping keys, not copy: [DateSeparator] swaps them for a localized label before
 * anything is drawn.
 */
const val TODAY_KEY = "__today__"

const val YESTERDAY_KEY = "__yesterday__"

private fun isSameDay(cal1: Calendar, cal2: Calendar): Boolean = cal1.get(Calendar.YEAR) == cal2.get(Calendar.YEAR) &&
    cal1.get(Calendar.DAY_OF_YEAR) == cal2.get(Calendar.DAY_OF_YEAR)

private fun isYesterday(cal1: Calendar, cal2: Calendar): Boolean {
    val yesterday = Calendar.getInstance()
    yesterday.timeInMillis = cal2.timeInMillis
    yesterday.add(Calendar.DAY_OF_YEAR, -1)

    return isSameDay(cal1, yesterday)
}
