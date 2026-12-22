package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme

@Composable
fun SearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
    placeholder: String = stringResource(R.string.search_conversations),
    isActive: Boolean = true,
    horizontalPadding: Dp = 20.dp,
    onSubmit: () -> Unit = {},
) {
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current

    LaunchedEffect(isActive) {
        if (isActive) {
            focusRequester.requestFocus()
        }
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (onBack != null) {
            // Back arrow
            IconButton(
                onClick = {
                    keyboardController?.hide()
                    onBack()
                },
                modifier = Modifier.size(24.dp),
            ) {
                NyxIcon(
                    glyph = NyxIcons.ChevronLeft,
                    contentDescription = stringResource(R.string.content_desc_back),
                    tint = NyxTheme.colors.content,
                    modifier = Modifier.size(24.dp),
                )
            }
        }

        // The field is where the secret code is typed on the chat list, so the keyboard is asked
        // to learn nothing from it, whichever list the bar is on
        NoPersonalizedLearning(enabled = true) {
            GlassTextField(
                value = query,
                onValueChange = onQueryChange,
                label = placeholder,
                modifier = Modifier.weight(1f),
                fieldModifier = Modifier.focusRequester(focusRequester),
                leadingIcon = NyxIcons.Search,
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
                keyboardActions = KeyboardActions(
                    onSearch = {
                        keyboardController?.hide()
                        onSubmit()
                    },
                ),
            )
        }
    }
}

@Composable
fun SearchHeader(
    query: String,
    onQueryChange: (String) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = stringResource(R.string.search_conversations),
    onSubmit: () -> Unit = {},
) {
    SearchBar(
        query = query,
        onQueryChange = onQueryChange,
        onBack = onBack,
        onSubmit = onSubmit,
        modifier = modifier,
        placeholder = placeholder,
        isActive = true,
    )
}

@Composable
fun SearchEmptyState(
    query: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        NyxIcon(
            glyph = NyxIcons.Search,
            contentDescription = null,
            tint = NyxTheme.colors.contentHint,
            modifier = Modifier.size(48.dp),
        )

        Text(
            text = stringResource(R.string.search_no_results_title),
            fontSize = 18.sp,
            color = NyxTheme.colors.content,
            fontWeight = FontWeight.Normal,
            fontFamily = com.nyx.nyxchat.ui.theme.BricolageGrotesque,
        )

        Text(
            text = stringResource(R.string.search_no_results_subtitle, query),
            fontSize = 14.sp,
            color = NyxTheme.colors.contentSecondary,
            fontWeight = FontWeight.Normal,
            fontFamily = Inter,
        )
    }
}
