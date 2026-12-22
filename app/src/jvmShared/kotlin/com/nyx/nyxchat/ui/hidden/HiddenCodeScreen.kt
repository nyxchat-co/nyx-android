package com.nyx.nyxchat.ui.hidden

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.security.PinStepUpHost
import com.nyx.nyxchat.ui.security.SecureDialogWindow
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.whistles.components.WhistleDefaults

/**
 * Settings -> Security -> Secret code.
 *
 * Opens on the PIN step-up and draws nothing else until it passes. Then it takes the code twice,
 * as four to eight digits, and saves it. A code that is set already is replaced, or removed, which
 * unhides every hidden chat.
 */
@Composable
fun HiddenCodeScreen(
    navigationHandler: NavigationHandler,
    modifier: Modifier = Modifier,
    viewModel: HiddenCodeViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(Unit) {
        viewModel.events.collect { event ->
            when (event) {
                HiddenCodeEvent.Close -> navigationHandler.navigateUp()
            }
        }
    }

    var confirmingRemoval by rememberSaveable { mutableStateOf(false) }

    PinStepUpHost(viewModel.stepUp, subtitle = stringResource(R.string.secret_code_step_up_subtitle))

    if (!uiState.unlocked) {
        Box(modifier = modifier.fillMaxSize().background(MaterialTheme.colorScheme.background))
        return
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .imePadding()
            .padding(horizontal = Dimensions.contentPaddingHorizontal),
        verticalArrangement = Arrangement.spacedBy(Dimensions.spacingMedium),
    ) {
        IconButton(
            onClick = navigationHandler::navigateUp,
            modifier = Modifier.semantics { role = Role.Button },
        ) {
            NyxIcon(
                glyph = NyxIcons.ChevronLeft,
                contentDescription = stringResource(R.string.settings_content_desc_back),
                modifier = Modifier.size(Dimensions.iconSizeMedium),
                tint = MaterialTheme.colorScheme.onBackground,
            )
        }
        if (uiState.isSet) {
            Text(
                text = stringResource(R.string.secret_code_status_set),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        SecretCodeForm(
            error = uiState.error,
            onSubmit = viewModel::onSubmit,
            isSaving = uiState.isSaving,
            modifier = Modifier.weight(1f).fillMaxWidth(),
        )
        if (uiState.isSet) {
            FlatButton(
                text = stringResource(R.string.secret_code_remove),
                onClick = { if (!uiState.isSaving) confirmingRemoval = true },
                fillMaxWidth = true,
                size = ButtonSize.Medium,
                fitOneLine = true,
            )
        }
    }

    if (confirmingRemoval) {
        RemoveSecretCodeDialog(
            onConfirm = {
                confirmingRemoval = false
                viewModel.onRemoveConfirmed()
            },
            onDismiss = { confirmingRemoval = false },
        )
    }
}

/** Asks before the code goes: every hidden chat comes back to the chat list with it. */
@Composable
private fun RemoveSecretCodeDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false),
    ) {
        SecureDialogWindow()
        Box(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background.copy(alpha = WhistleDefaults.SCRIM_ALPHA))
                    .clickable(onClick = onDismiss),
            )
            val sheetShape = RoundedCornerShape(
                topStart = Dimensions.modalCornerRadius,
                topEnd = Dimensions.modalCornerRadius,
            )
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(color = MaterialTheme.colorScheme.surface, shape = sheetShape)
                    .border(
                        width = Dimensions.borderWidthThin,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = WhistleDefaults.BORDER_ALPHA),
                        shape = sheetShape,
                    )
                    .padding(horizontal = Dimensions.contentPaddingHorizontal, vertical = Dimensions.paddingMedium),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Dimensions.buttonGap),
            ) {
                Text(
                    text = stringResource(R.string.secret_code_remove_confirm),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().semantics { heading() },
                )
                GlassButton(
                    text = stringResource(R.string.secret_code_remove),
                    onClick = onConfirm,
                    fillMaxWidth = true,
                    icon = null,
                    size = ButtonSize.Medium,
                    fitOneLine = true,
                )
                FlatButton(
                    text = stringResource(R.string.button_cancel),
                    onClick = onDismiss,
                    fillMaxWidth = true,
                    size = ButtonSize.Medium,
                    fitOneLine = true,
                )
            }
        }
    }
}
