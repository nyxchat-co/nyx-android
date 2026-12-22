package com.nyx.nyxchat.ui.hidden

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.components.ListEntryRow
import com.nyx.nyxchat.ui.icons.NyxIcons

/** The row the right secret code shows above a search's results: it opens the hidden chats. */
@Composable
fun HiddenChatsRow(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ListEntryRow(icon = NyxIcons.EyeOff, label = stringResource(R.string.hidden_chats_row), onClick = onClick, modifier = modifier)
}
