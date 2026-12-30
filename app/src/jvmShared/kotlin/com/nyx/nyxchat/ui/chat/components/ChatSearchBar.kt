package com.nyx.nyxchat.ui.chat.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.chat.ComposerKeyboard
import com.nyx.nyxchat.ui.components.GlassTextField
import com.nyx.nyxchat.ui.components.NoPersonalizedLearning
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme

/**
 * The header while the conversation is being searched: a way out, the query field and a clear
 * button. It takes the place of the conversation header rather than sitting under it, so the
 * field has the room a title would have had.
 *
 * The field takes focus and raises the keyboard when it first appears.
 */
@Composable
internal fun ChatSearchHeader(
    query: String,
    onQueryChange: (String) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val fieldDescription = stringResource(R.string.chat_search_field_description)
    val placeholder = stringResource(R.string.chat_search_placeholder)

    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
        keyboard?.show()
    }

    // What is searched for in a conversation is as private as what is written in it, so the
    // keyboard is asked to keep it out of its learning in every conversation type, the way the
    // organisation directory's search does. The wrapper holds no layout, so the Row is unchanged.
    NoPersonalizedLearning {
        Row(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            IconButton(
                onClick = onClose,
                modifier = Modifier
                    .size(Dimensions.minTouchTarget)
                    .semantics { role = Role.Button },
            ) {
                NyxIcon(
                    glyph = NyxIcons.ChevronLeft,
                    contentDescription = stringResource(R.string.chat_search_close),
                    tint = NyxTheme.colors.content,
                    modifier = Modifier.size(24.dp),
                )
            }

            GlassTextField(
                value = query,
                onValueChange = onQueryChange,
                label = placeholder,
                description = fieldDescription,
                modifier = Modifier.weight(1f),
                fieldModifier = Modifier.focusRequester(focusRequester),
                leadingIcon = NyxIcons.Search,
                singleLine = true,
                keyboardOptions = ComposerKeyboard.searchKeyboardOptions(),
                keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
            )

            if (query.isNotEmpty()) {
                IconButton(
                    onClick = { onQueryChange("") },
                    modifier = Modifier
                        .size(Dimensions.minTouchTarget)
                        .semantics { role = Role.Button },
                ) {
                    NyxIcon(
                        glyph = NyxIcons.X,
                        contentDescription = stringResource(R.string.chat_search_clear),
                        tint = NyxTheme.colors.content,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
        }
    }
}

/**
 * What the search bar says about the matches: "N of M" while there are some, "No results" once a
 * query has been searched and found nothing, and nothing before that.
 */
@Composable
internal fun searchStatusText(position: Int, total: Int, noResults: Boolean): String = when {
    noResults -> stringResource(R.string.chat_search_no_results)
    total > 0 -> stringResource(R.string.chat_search_position, position, total)
    else -> ""
}

/**
 * The bar that stands where the composer does while searching: the position among the matches and
 * the arrows between them. Up goes to the next older match, down to the next newer one.
 *
 * [modifier] carries the glass, so the bar reads as the surface the composer is.
 */
@Composable
internal fun ChatSearchNavigationBar(
    position: Int,
    total: Int,
    noResults: Boolean,
    canGoOlder: Boolean,
    canGoNewer: Boolean,
    onOlder: () -> Unit,
    onNewer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = Dimensions.paddingMedium),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = searchStatusText(position, total, noResults),
            fontFamily = Inter,
            fontWeight = FontWeight.Normal,
            fontSize = 14.sp,
            color = NyxTheme.colors.content,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            // Typing changes the count under a user who is looking at the field, not at this text
            modifier = Modifier
                .weight(1f)
                .semantics { liveRegion = LiveRegionMode.Polite },
        )

        SearchArrow(
            enabled = canGoOlder,
            onClick = onOlder,
            description = stringResource(R.string.chat_search_previous),
            up = true,
        )
        SearchArrow(
            enabled = canGoNewer,
            onClick = onNewer,
            description = stringResource(R.string.chat_search_next),
            up = false,
        )
    }
}

@Composable
private fun SearchArrow(
    enabled: Boolean,
    onClick: () -> Unit,
    description: String,
    up: Boolean,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .size(Dimensions.minTouchTarget)
            .semantics { role = Role.Button },
    ) {
        NyxIcon(
            glyph = if (up) NyxIcons.ChevronUp else NyxIcons.ChevronDown,
            contentDescription = description,
            tint = NyxTheme.colors.content.copy(alpha = if (enabled) 1f else DISABLED_ARROW_ALPHA),
            modifier = Modifier.size(28.dp),
        )
    }
}

private const val DISABLED_ARROW_ALPHA = 0.3f
