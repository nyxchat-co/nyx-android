package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.nyx.nyxchat.ui.theme.Dimensions

/**
 * A screen's column that fills the space it is given and scrolls when its content is taller (a
 * phone turned sideways, a large font). A `weight` child, a spacer that pushes the last part to
 * the bottom say, still takes the free room while everything fits, since the column is never
 * shorter than the space. It runs at most [Dimensions.contentMaxWidth] wide, centred; [modifier]
 * (background, insets, padding) goes around it.
 */
@Composable
fun ScrollingScreenColumn(
    modifier: Modifier = Modifier,
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    horizontalAlignment: Alignment.Horizontal = Alignment.Start,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scrollState = rememberScrollState()
    ScrollbarOverlay(scrollState, modifier) {
        BoxWithConstraints(contentAlignment = Alignment.TopCenter) {
            Column(
                modifier = Modifier
                    .widthIn(max = Dimensions.contentMaxWidth)
                    .fillMaxWidth()
                    .heightIn(min = maxHeight)
                    .verticalScroll(scrollState),
                verticalArrangement = verticalArrangement,
                horizontalAlignment = horizontalAlignment,
                content = content,
            )
        }
    }
}
