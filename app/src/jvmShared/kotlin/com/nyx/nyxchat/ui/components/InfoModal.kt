package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.icons.NyxGlyph
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme
import dev.chrisbanes.haze.HazeState

/**
 * InfoModal is a reusable bottom modal component for displaying important information,
 * warnings, and confirmations to users. It follows the app's design system with
 * glassmorphism effects and consistent spacing.
 *
 * @param isVisible Controls whether the modal is displayed
 * @param title The main title text
 * @param message The body message text
 * @param primaryButtonText Text for the primary action button
 * @param secondaryButtonText Optional text for secondary action button
 * @param onPrimaryClick Callback for primary button press
 * @param onSecondaryClick Optional callback for secondary button press
 * @param onDismiss Callback for modal dismissal
 * @param isError Whether this is an error modal (affects styling)
 * @param isDismissible Whether the modal can be dismissed by clicking outside or back button
 * @param icon Neutral header icon drawn in the content colour; null keeps the red warning icon
 * @param hazeState The host screen's blur source; the backdrop blurs it the way [BottomSheetModal]
 *   does. Null falls back to the app-wide source.
 * @param blursOwnContent True for a screen that blurs its own content, so no backdrop blur is added
 */
@Composable
fun InfoModal(
    isVisible: Boolean,
    title: String,
    message: String,
    primaryButtonText: String,
    secondaryButtonText: String? = null,
    onPrimaryClick: () -> Unit,
    onSecondaryClick: (() -> Unit)? = null,
    tertiaryButtonText: String? = null,
    onTertiaryClick: (() -> Unit)? = null,
    onDismiss: () -> Unit,
    isError: Boolean = false,
    isDismissible: Boolean = true,
    icon: NyxGlyph? = null,
    hazeState: HazeState? = null,
    blursOwnContent: Boolean = false,
) {
    if (!isVisible) return

    ModalFrame(
        onDismiss = onDismiss.takeIf { isDismissible },
        scrim = NyxTheme.colors.scrim,
        hazeState = hazeState,
        blursBehind = !blursOwnContent,
    ) {
        if (LocalModalLook.current.isWindow) {
            WindowNotice(title = title, message = message) {
                tertiaryButtonText?.let { FlatButton(text = it, onClick = onTertiaryClick ?: onDismiss, size = ButtonSize.Window) }
                secondaryButtonText?.let { FlatButton(text = it, onClick = onSecondaryClick ?: onDismiss, size = ButtonSize.Window) }
                GlassButton(text = primaryButtonText, onClick = onPrimaryClick, size = ButtonSize.Window, icon = null)
            }
        } else {
            // Bottom modal with glass morphism effect
            Box(
                modifier = Modifier
                    .widthIn(max = Dimensions.contentMaxWidth)
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter)
                    .background(
                        color = NyxTheme.colors.sheetGlass,
                        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                    )
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 40.dp, vertical = 40.dp),
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(Dimensions.sectionGap),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (icon != null) {
                        NyxIcon(
                            glyph = icon,
                            contentDescription = null,
                            modifier = Modifier.size(40.dp),
                            tint = NyxTheme.colors.content,
                        )
                    } else {
                        NyxIcon(
                            glyph = NyxIcons.AlertTriangle,
                            contentDescription = stringResource(R.string.content_desc_warning_modal),
                            modifier = Modifier.size(40.dp),
                            tint = NyxTheme.colors.errorText,
                        )
                    }

                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(Dimensions.textGap),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        // Title
                        Text(
                            text = title,
                            fontFamily = Inter,
                            fontWeight = FontWeight.Medium,
                            fontSize = 18.sp,
                            color = NyxTheme.colors.content,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )

                        // Message
                        Text(
                            text = message,
                            fontFamily = Inter,
                            fontWeight = FontWeight.Normal,
                            fontSize = 16.sp,
                            color = NyxTheme.colors.content,
                            textAlign = TextAlign.Center,
                            lineHeight = 24.sp,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    // Button section
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        // Primary button
                        GlassButton(
                            text = primaryButtonText,
                            onClick = onPrimaryClick,
                            fillMaxWidth = true,
                            size = ButtonSize.Medium,
                            fitOneLine = true,
                        )

                        // Secondary button if provided
                        secondaryButtonText?.let { buttonText ->
                            FlatButton(
                                text = buttonText,
                                onClick = onSecondaryClick ?: onDismiss,
                                fillMaxWidth = true,
                                size = ButtonSize.Medium,
                                fitOneLine = true,
                            )
                        }

                        tertiaryButtonText?.let { buttonText ->
                            FlatButton(
                                text = buttonText,
                                onClick = onTertiaryClick ?: onDismiss,
                                fillMaxWidth = true,
                                size = ButtonSize.Medium,
                                fitOneLine = true,
                            )
                        }
                    }
                }
            }
        }
    }
}
