package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import com.nyx.nyxchat.ui.theme.NyxTheme

/**
 * What every search field of the desktop's window is typed into: [label] while it is empty, and nothing learned from the text.
 * [frame] draws the field around it.
 */
@Composable
internal fun SearchInput(
    query: String,
    label: String,
    style: TextStyle,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    frame: @Composable (input: @Composable () -> Unit) -> Unit,
) {
    val colors = NyxTheme.colors
    // What is searched for is as private as what is written
    NoPersonalizedLearning {
        BasicTextField(
            value = query,
            onValueChange = onQueryChange,
            modifier = modifier.semantics { contentDescription = label },
            singleLine = true,
            textStyle = style.copy(color = colors.content),
            cursorBrush = SolidColor(colors.content),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
            decorationBox = { field ->
                frame {
                    Box {
                        if (query.isEmpty()) Text(label, style = style, color = colors.contentHint, maxLines = 1)
                        field()
                    }
                }
            },
        )
    }
}
