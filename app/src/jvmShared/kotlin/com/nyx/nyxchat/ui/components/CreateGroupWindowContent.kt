package com.nyx.nyxchat.ui.components

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.chat.ComposerKeyboard
import com.nyx.nyxchat.ui.groupmembers.MemberCandidate
import com.nyx.nyxchat.ui.groupmembers.matching
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.NyxTheme

/**
 * The new-group panel of a desktop window: the name, the contacts to invite with it, and the buttons in a row.
 *
 * @param candidates who can be invited; null while there is no list to show
 * @param invitesOffered false at Maximum: the panel says where people are added instead
 * @param onCreate takes the chosen contacts' DIDs in our chats with them
 */
@Composable
internal fun ColumnScope.CreateGroupWindowContent(
    groupName: String,
    candidates: List<MemberCandidate>?,
    invitesOffered: Boolean,
    isLoading: Boolean,
    @StringRes error: Int?,
    onGroupNameChange: (String) -> Unit,
    onCancel: () -> Unit,
    onCreate: (members: List<String>) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    // A chat that left the list while it was picked is no longer picked
    val chosen = candidates.orEmpty().map { it.pairwiseDid }.filter { it in selected }
    val canCreate = !isLoading && groupName.isNotBlank()
    val create = { if (canCreate) onCreate(chosen) }
    val nameFocus = remember { FocusRequester() }

    Column(modifier = Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        WindowTitle(stringResource(R.string.create_group_title), Modifier.padding(start = Inset, top = Inset, end = Inset))

        NoPersonalizedLearning {
            GlassTextField(
                value = groupName,
                onValueChange = onGroupNameChange,
                label = stringResource(R.string.create_group_name_placeholder),
                modifier = Modifier.padding(horizontal = Inset),
                fieldModifier = Modifier.focusRequester(nameFocus),
                singleLine = true,
                keyboardOptions = ComposerKeyboard.nameKeyboardOptions(),
                keyboardActions = KeyboardActions(onDone = { create() }),
            )
        }

        if (invitesOffered) {
            Column(modifier = Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Explanation(stringResource(R.string.group_members_picker_subtitle))
                if (candidates != null && candidates.isEmpty()) {
                    Explanation(stringResource(R.string.group_members_picker_empty_title))
                } else if (candidates != null) {
                    ChatSearchField(query, onQueryChange = { query = it }, modifier = Modifier.padding(horizontal = Inset))
                    val visible = candidates.matching(query)
                    if (visible.isEmpty()) {
                        Explanation(stringResource(R.string.group_members_picker_no_matches, query))
                    } else {
                        LazyColumn(modifier = Modifier.weight(1f, fill = false).heightIn(max = ListMaxHeight)) {
                            items(visible, key = { "member_${it.conversationId}" }) { candidate ->
                                val isSelected = candidate.pairwiseDid in selected
                                CandidateRow(candidate, isSelected) {
                                    selected = if (isSelected) selected - candidate.pairwiseDid else selected + candidate.pairwiseDid
                                }
                            }
                        }
                    }
                }
            }
        } else {
            Explanation(stringResource(R.string.group_invite_from_main_device))
        }

        error?.let { Explanation(stringResource(it), isError = true) }

        WindowActions(Modifier.padding(horizontal = Inset)) {
            Box(Modifier.weight(1f).align(Alignment.CenterVertically)) {
                if (chosen.isNotEmpty()) {
                    Text(
                        text = pluralStringResource(R.plurals.calls_selected_count, chosen.size, chosen.size),
                        style = explanationStyle(),
                        color = NyxTheme.colors.contentSecondary,
                    )
                }
            }
            FlatButton(text = stringResource(R.string.create_group_cancel), onClick = onCancel, size = ButtonSize.Window)
            GlassButton(
                text = stringResource(R.string.create_group_create),
                onClick = create,
                enabled = canCreate,
                size = ButtonSize.Window,
                icon = null,
            )
        }
    }

    LaunchedEffect(Unit) { nameFocus.requestFocus() }
}

@Composable
private fun explanationStyle() = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp)

@Composable
private fun Explanation(text: String, isError: Boolean = false) {
    Text(
        text = text,
        style = explanationStyle(),
        color = if (isError) NyxTheme.colors.errorText else NyxTheme.colors.contentSecondary,
        modifier = Modifier.padding(horizontal = Inset),
    )
}

@Composable
private fun ChatSearchField(query: String, onQueryChange: (String) -> Unit, modifier: Modifier = Modifier) {
    val colors = NyxTheme.colors
    val label = stringResource(R.string.group_members_picker_search_placeholder)
    val style = MaterialTheme.typography.bodyMedium
    // What is searched for is as private as what is written
    NoPersonalizedLearning {
        BasicTextField(
            value = query,
            onValueChange = onQueryChange,
            modifier = modifier.fillMaxWidth().semantics { contentDescription = label },
            singleLine = true,
            textStyle = style.copy(color = colors.content),
            cursorBrush = SolidColor(colors.content),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
            decorationBox = { field ->
                Row(
                    modifier = Modifier
                        .height(38.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(colors.content.copy(alpha = 0.05f))
                        .padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    NyxIcon(glyph = NyxIcons.Search, contentDescription = null, tint = colors.contentHint, modifier = Modifier.size(18.dp))
                    Box(Modifier.weight(1f)) {
                        if (query.isEmpty()) Text(label, style = style, color = colors.contentHint, maxLines = 1)
                        field()
                    }
                }
            },
        )
    }
}

@Composable
private fun CandidateRow(candidate: MemberCandidate, selected: Boolean, onToggle: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .toggleable(value = selected, role = Role.Checkbox, onValueChange = { onToggle() })
            .padding(Inset),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AvatarImage(
            name = candidate.displayName,
            seed = candidate.conversationId,
            imageUrl = candidate.avatarUrl,
            avatar = candidate.avatar,
            size = 36.dp,
            cornerRadius = 11.dp,
        )
        Text(
            text = candidate.displayName,
            style = MaterialTheme.typography.titleMedium,
            color = NyxTheme.colors.content,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        CheckBox(selected)
    }
}

/** The mark only: the row it stands in is the toggle. */
@Composable
private fun CheckBox(checked: Boolean) {
    val colors = NyxTheme.colors
    val shape = RoundedCornerShape(7.dp)
    Box(
        modifier = Modifier
            .size(22.dp)
            .then(if (checked) Modifier.background(colors.content, shape) else Modifier.border(1.5.dp, colors.content.copy(alpha = 0.3f), shape)),
        contentAlignment = Alignment.Center,
    ) {
        if (checked) NyxIcon(glyph = NyxIcons.Check, contentDescription = null, tint = colors.onContent, modifier = Modifier.size(14.dp))
    }
}

// What the panel's own inset leaves to reach the title's line; a row's highlight runs this far outside it
private val Inset = 8.dp
private val ListMaxHeight = 260.dp
