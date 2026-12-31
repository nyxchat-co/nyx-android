package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.MessageSearchResult
import com.nyx.nyxchat.ui.platform.currentLocale
import com.nyx.nyxchat.ui.platform.formatDayAndMonth
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.SearchHighlight
import com.nyx.nyxchat.ui.whistles.components.OrgLogo
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Displays a single message search result item like WhatsApp/Viber.
 * Shows:
 * - Avatar (conversation avatar or initials)
 * - Conversation/contact name
 * - Message snippet with highlighted matching text
 * - Timestamp
 */
@Composable
fun MessageSearchResultItem(
    result: MessageSearchResult,
    searchQuery: String,
    onClick: (MessageSearchResult) -> Unit,
    modifier: Modifier = Modifier,
) {
    // The note to self has no name of its own: the row says it in the user's language
    val conversationName = if (result.conversationType == ConversationType.NOTE_TO_SELF) {
        stringResource(R.string.note_to_self_title)
    } else {
        result.conversationName
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable { onClick(result) }
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Avatar - use consistent AvatarImage component with rounded corners; a whistle thread shows
        // its organisation's logo through OrgLogo, which keeps it out of Coil's disk cache
        if (result.conversationType == ConversationType.WHISTLE) {
            OrgLogo(
                name = result.conversationName,
                logoUrl = result.conversationAvatarUrl,
                size = 48.dp,
                cornerRadius = 16.dp,
            )
        } else if (result.conversationType == ConversationType.NOTE_TO_SELF) {
            NoteToSelfAvatar(size = 48.dp, cornerRadius = 16.dp)
        } else {
            AvatarImage(
                name = result.conversationName,
                seed = result.conversationId,
                imageUrl = result.conversationAvatarUrl,
                avatar = result.conversationAvatar,
                size = 48.dp,
                cornerRadius = 16.dp,
            )
        }

        // Content
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(Dimensions.textGapTight),
        ) {
            // Header row: Name + Timestamp
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Conversation name
                Text(
                    text = conversationName,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = NyxTheme.colors.content,
                    fontFamily = Inter,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )

                // Timestamp
                Text(
                    text = formatSearchResultTimestamp(result.timestamp, currentLocale()),
                    fontSize = 12.sp,
                    color = NyxTheme.colors.contentHint,
                    fontFamily = Inter,
                )
            }

            // Sender name (for groups) + Message snippet
            val snippet = result.getMatchSnippet(searchQuery)

            // For groups, show sender name prefix
            if (result.isGroupMessage && !result.isFromCurrentUser) {
                Text(
                    text = buildAnnotatedString {
                        withStyle(SpanStyle(color = NyxTheme.colors.content.copy(alpha = 0.7f))) {
                            append("${result.senderName}: ")
                        }
                        // Before match
                        withStyle(SpanStyle(color = NyxTheme.colors.contentHint)) {
                            append(snippet.beforeMatch)
                        }
                        // Highlighted match
                        if (snippet.hasMatch) {
                            withStyle(SearchHighlight.style(NyxTheme.colors.content)) {
                                append(snippet.matchText)
                            }
                        }
                        // After match
                        withStyle(SpanStyle(color = NyxTheme.colors.contentHint)) {
                            append(snippet.afterMatch)
                        }
                    },
                    fontSize = 14.sp,
                    fontFamily = Inter,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            } else {
                // Direct message or own message in group
                val prefix = if (result.isFromCurrentUser) {
                    stringResource(R.string.search_result_you_prefix)
                } else {
                    ""
                }

                Text(
                    text = buildAnnotatedString {
                        if (prefix.isNotEmpty()) {
                            withStyle(SpanStyle(color = NyxTheme.colors.content.copy(alpha = 0.7f))) {
                                append(prefix)
                            }
                        }
                        // Before match
                        withStyle(SpanStyle(color = NyxTheme.colors.contentHint)) {
                            append(snippet.beforeMatch)
                        }
                        // Highlighted match
                        if (snippet.hasMatch) {
                            withStyle(SearchHighlight.style(NyxTheme.colors.content)) {
                                append(snippet.matchText)
                            }
                        }
                        // After match
                        withStyle(SpanStyle(color = NyxTheme.colors.contentHint)) {
                            append(snippet.afterMatch)
                        }
                    },
                    fontSize = 14.sp,
                    fontFamily = Inter,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Format timestamp for search results
 * - Today: "HH:mm"
 * - This week: "Mon", "Tue", etc.
 * - This year: day and month
 * - Older: day, month and year
 *
 * [locale] is the app's language, which the weekday and the dates are written in.
 */
internal fun formatSearchResultTimestamp(timestamp: Long, locale: Locale): String {
    val messageDate = Calendar.getInstance().apply { timeInMillis = timestamp }
    val now = Calendar.getInstance()

    val isToday = messageDate.get(Calendar.YEAR) == now.get(Calendar.YEAR) &&
        messageDate.get(Calendar.DAY_OF_YEAR) == now.get(Calendar.DAY_OF_YEAR)

    val isThisWeek = messageDate.get(Calendar.YEAR) == now.get(Calendar.YEAR) &&
        messageDate.get(Calendar.WEEK_OF_YEAR) == now.get(Calendar.WEEK_OF_YEAR)

    val isThisYear = messageDate.get(Calendar.YEAR) == now.get(Calendar.YEAR)

    return when {
        isToday -> SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(timestamp))
        isThisWeek -> SimpleDateFormat("EEE", locale).format(Date(timestamp))
        else -> formatDayAndMonth(timestamp, locale, withYear = !isThisYear)
    }
}
