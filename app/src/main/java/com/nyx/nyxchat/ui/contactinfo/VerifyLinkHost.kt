package com.nyx.nyxchat.ui.contactinfo

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme
import dev.chrisbanes.haze.HazeState

/**
 * The sheet of a verification link opened from outside Nyx, over whatever the user is on. It
 * stays: any page can fire the link, so the user is asked before anything is verified, and told to
 * go on only if the contact sent it outside Nyx.
 */
@Composable
fun VerifyLinkHost(
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
    viewModel: VerifyLinkViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    VerifyLinkSheet(
        state = state,
        onConfirmed = viewModel::onConfirmed,
        onDismissed = viewModel::onDismissed,
        modifier = modifier,
        hazeState = hazeState,
    )
}

/** [VerifyLinkHost] over a given [state], so a test can drive it without a view model. */
@Composable
internal fun VerifyLinkSheet(
    state: VerifyLinkUiState,
    onConfirmed: (conversationId: String) -> Unit,
    onDismissed: () -> Unit,
    modifier: Modifier = Modifier,
    hazeState: HazeState? = null,
) {
    when (state) {
        VerifyLinkUiState.Idle -> Unit
        is VerifyLinkUiState.Confirm -> BottomSheetModal(
            title = stringResource(R.string.verify_link_title, state.contactName),
            onDismiss = onDismissed,
            modifier = modifier,
            hazeState = hazeState,
        ) {
            SheetBody(text = stringResource(R.string.verify_link_body), primary = stringResource(R.string.verify_link_confirm), onPrimary = { onConfirmed(state.conversationId) }, onCancel = onDismissed)
        }
        VerifyLinkUiState.Own -> BottomSheetModal(title = "", onDismiss = onDismissed, modifier = modifier, hazeState = hazeState) {
            SheetBody(text = stringResource(R.string.verify_link_own), primary = stringResource(R.string.verify_link_ok), onPrimary = onDismissed, onCancel = null)
        }
        VerifyLinkUiState.NoMatch -> BottomSheetModal(title = "", onDismiss = onDismissed, modifier = modifier, hazeState = hazeState) {
            SheetBody(text = stringResource(R.string.verify_link_no_match), primary = stringResource(R.string.verify_link_ok), onPrimary = onDismissed, onCancel = null)
        }
    }
}

@Composable
private fun SheetBody(text: String, primary: String, onPrimary: () -> Unit, onCancel: (() -> Unit)?) {
    Column(modifier = Modifier.padding(horizontal = 8.dp)) {
        Text(text = text, fontFamily = Inter, fontSize = 14.sp, color = NyxTheme.colors.content.copy(alpha = 0.85f))
        Spacer(Modifier.height(Dimensions.sectionGap))
        if (onCancel == null) {
            GlassButton(
                text = primary,
                onClick = onPrimary,
                size = ButtonSize.Medium,
                fillMaxWidth = true,
                icon = null,
                fitOneLine = true,
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(Dimensions.buttonGap)) {
                GlassButton(
                    text = primary,
                    onClick = onPrimary,
                    fillMaxWidth = true,
                    size = ButtonSize.Medium,
                    icon = null,
                    fitOneLine = true,
                )
                FlatButton(
                    text = stringResource(R.string.button_cancel),
                    onClick = onCancel,
                    fillMaxWidth = true,
                    size = ButtonSize.Medium,
                    fitOneLine = true,
                )
            }
        }
    }
}
