package com.nyx.nyxchat.ui.window

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.platform.BackHandler
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme

internal const val FIELD_ALPHA = 0.05f
private val FieldShape = RoundedCornerShape(12.dp)
private val FieldText = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp)

/** A search field of the window. Enter calls [onSubmit], with back true while Shift is held. */
@Composable
internal fun WindowSearchField(
    query: String,
    label: String,
    focus: FocusRequester,
    onQueryChange: (String) -> Unit,
    onSubmit: (back: Boolean) -> Unit,
    onEscape: () -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 38.dp,
) {
    val colors = NyxTheme.colors
    var focused by remember { mutableStateOf(false) }
    BackHandler(enabled = focused, onBack = onEscape)
    BasicTextField(
        value = query,
        onValueChange = onQueryChange,
        singleLine = true,
        textStyle = FieldText.copy(color = colors.content),
        cursorBrush = SolidColor(colors.content),
        modifier = modifier
            .fillMaxWidth()
            .focusRequester(focus)
            .onFocusChanged { focused = it.isFocused }
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (event.key) {
                    Key.Enter, Key.NumPadEnter -> {
                        onSubmit(event.isShiftPressed)
                        true
                    }
                    else -> false
                }
            }
            .semantics { contentDescription = label },
        decorationBox = { field ->
            Row(
                modifier = Modifier
                    .height(height)
                    .clip(FieldShape)
                    .background(colors.content.copy(alpha = FIELD_ALPHA * if (focused) 2 else 1))
                    .padding(start = 12.dp, end = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                NyxIcon(glyph = NyxIcons.Search, contentDescription = null, tint = colors.contentHint, modifier = Modifier.size(18.dp))
                Box(Modifier.weight(1f)) {
                    if (query.isEmpty()) Text(label, style = FieldText, color = colors.contentHint, maxLines = 1)
                    field()
                }
                if (query.isNotEmpty()) {
                    WindowIconButton(
                        icon = NyxIcons.X,
                        label = stringResource(R.string.desktop_search_clear),
                        onClick = { onQueryChange("") },
                        size = 30.dp,
                        corner = 9.dp,
                        iconSize = 16.dp,
                        tint = colors.contentSecondary,
                    )
                }
            }
        },
    )
}
