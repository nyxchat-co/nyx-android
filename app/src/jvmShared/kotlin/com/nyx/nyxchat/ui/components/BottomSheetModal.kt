package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.tracked
import dev.chrisbanes.haze.HazeState

/**
 * A titled modal over the blurred app: a sheet on the phone, a panel in the middle of a desktop window.
 *
 * The sheet runs at most [Dimensions.contentMaxWidth] wide, centred, and never taller than the
 * window: its content scrolls under the title when a sideways phone is too short for it. A
 * [content] that scrolls by itself (a lazy list, a column with its own `verticalScroll`) passes
 * `scrollable = false` and keeps that scroll, since two nested scrolls would measure the inner
 * one without a height limit.
 *
 * @param windowDismissible false where Escape and a click beside a window's panel must not do what [onDismiss] does
 */
@Composable
fun BottomSheetModal(
    title: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
    scrollable: Boolean = true,
    windowWidth: Dp = PanelWidth,
    windowDismissible: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    ModalFrame(
        onDismiss = onDismiss.takeIf { windowDismissible || !LocalModalLook.current.isWindow },
        properties = sheetDialogProperties(),
        scrim = NyxTheme.colors.scrim,
        hazeState = hazeState,
        scrolls = false,
        width = windowWidth,
    ) {
        val isWindow = LocalModalLook.current.isWindow
        Column(
            modifier = modifier
                .align(Alignment.BottomCenter)
                .widthIn(max = Dimensions.contentMaxWidth)
                .fillMaxWidth()
                // A sheet's rows are inset by 8 dp, which puts them in line with the title at the panel's 24 dp
                .sheetOnPhone(window = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 24.dp)) {
                    windowInsetsPadding(WindowInsets.statusBars)
                        .windowInsetsPadding(WindowInsets.ime)
                        .background(
                            NyxTheme.colors.sheetGlass,
                            RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                        )
                        .windowInsetsPadding(WindowInsets.navigationBars)
                        .padding(12.dp)
                },
        ) {
            // Title section - only show if title is not empty
            if (title.isNotEmpty()) {
                if (isWindow) {
                    WindowTitle(title, Modifier.padding(start = 8.dp, top = 8.dp, end = 8.dp, bottom = 20.dp))
                } else {
                    Text(
                        text = title,
                        fontFamily = BricolageGrotesque,
                        fontSize = 16.sp,
                        color = NyxTheme.colors.content,
                        letterSpacing = tracked((-0.8).sp),
                        fontWeight = FontWeight.Normal,
                        modifier = Modifier.padding(start = 8.dp, top = 10.dp, end = 8.dp, bottom = Dimensions.textGap),
                    )
                }
            }

            // Custom content
            if (scrollable) {
                Column(modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    content()
                }
            } else {
                content()
            }

            if (!isWindow) Spacer(modifier = Modifier.height(12.dp))
        }
    }
}
