package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.nyx.nyxchat.ui.security.SecureDialogWindow
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.tracked
import dev.chrisbanes.haze.HazeState

/**
 * Reusable bottom sheet modal component with blur backdrop
 * Styled to match Nyx design system with glass morphism effect
 *
 * The sheet runs at most [Dimensions.contentMaxWidth] wide, centred, and never taller than the
 * window: its content scrolls under the title when a sideways phone is too short for it. A
 * [content] that scrolls by itself (a lazy list, a column with its own `verticalScroll`) passes
 * `scrollable = false` and keeps that scroll, since two nested scrolls would measure the inner
 * one without a height limit.
 */
@Composable
fun BottomSheetModal(
    title: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
    scrollable: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val modalHaze = rememberModalHaze(hazeState)

    Dialog(
        onDismissRequest = onDismiss,
        properties = sheetDialogProperties(),
    ) {
        SecureDialogWindow()
        Box(
            modifier = Modifier.fillMaxSize(),
        ) {
            // Backdrop overlay with blur effect
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .let { mod ->
                        if (modalHaze != null) {
                            mod.glassBlur(modalHaze)
                        } else {
                            mod
                        }
                    }
                    .background(NyxTheme.colors.scrim)
                    .clickable { onDismiss() },
            )

            // Bottom sheet modal container
            Column(
                modifier = modifier
                    .align(Alignment.BottomCenter)
                    .widthIn(max = Dimensions.contentMaxWidth)
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.statusBars)
                    .windowInsetsPadding(WindowInsets.ime)
                    .background(
                        NyxTheme.colors.sheetGlass,
                        RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                    )
                    .windowInsetsPadding(WindowInsets.navigationBars)
                    .padding(12.dp),
            ) {
                // Title section - only show if title is not empty
                if (title.isNotEmpty()) {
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

                // Custom content
                if (scrollable) {
                    Column(modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                        content()
                    }
                } else {
                    content()
                }

                Spacer(modifier = Modifier.height(12.dp))
            }
        }
    }
}
