package com.nyx.nyxchat.ui.hidden

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.hidden.HiddenCodePolicy
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.FloatingSheetActions
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.GlassTextField
import com.nyx.nyxchat.ui.components.NoPersonalizedLearning
import com.nyx.nyxchat.ui.components.glassBlur
import com.nyx.nyxchat.ui.components.rememberModalHaze
import com.nyx.nyxchat.ui.platform.rememberIsChangingConfigurations
import com.nyx.nyxchat.ui.security.ProtectedSurface
import com.nyx.nyxchat.ui.security.SecureDialogWindow
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.whistles.components.WhistleDefaults

/**
 * The sheet that sets the secret code, shown when a hide finds none: the code twice, as four to
 * eight digits. The digits stay in this composable and are handed to [onSubmit] once; nothing about
 * them is saved with the screen's state. Drawn in a secured dialog window like the other dialogs.
 */
@Composable
fun SecretCodeSheet(
    error: SecretCodeError?,
    onSubmit: (code: String, repeat: String) -> Unit,
    onDismiss: () -> Unit,
) {
    SecretCodeDialog(onDismiss = onDismiss) { sheet ->
        SecretCodeForm(
            error = error,
            onSubmit = onSubmit,
            onCancel = onDismiss,
            modifier = sheet,
        )
    }
}

/**
 * The sheet that asks for the secret code once, for a hide and for a hidden note to self. Nothing
 * says whether the code was right: [onSubmit] gets the digits as typed and the caller closes the
 * sheet either way. Held in a secured dialog window like [SecretCodeSheet].
 */
@Composable
fun SecretCodeEntrySheet(
    onSubmit: (code: String) -> Unit,
    onDismiss: () -> Unit,
) {
    SecretCodeDialog(onDismiss = onDismiss) { sheet ->
        val draft = rememberSecretCodeDraft()
        var code by draft::code
        val canSubmit = code.length >= HiddenCodePolicy.MIN_LENGTH

        FloatingSheetActions(
            modifier = sheet,
            horizontalPadding = 0.dp,
            buttons = {
                CodeButtons(
                    confirmText = stringResource(R.string.pin_entry_continue),
                    canConfirm = canSubmit,
                    onConfirm = { onSubmit(code) },
                    onCancel = onDismiss,
                )
            },
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Dimensions.spacingMedium),
            ) {
                SecretCodeTitle()
                NoPersonalizedLearning(enabled = true) {
                    CodeField(
                        value = code,
                        onValueChange = { code = it.filter(Char::isAsciiDigit).take(HiddenCodePolicy.MAX_LENGTH) },
                        placeholder = stringResource(R.string.secret_code_hint_enter),
                        imeAction = ImeAction.Done,
                        modifier = Modifier.liftedOverButton(),
                        onDone = { if (canSubmit) onSubmit(code) },
                    )
                }
                SecretCodeStatus(error = null)
            }
        }
    }
}

/** The dialog window, scrim and bottom sheet both code sheets share; [content] gets the modifier of the sheet. */
@Composable
private fun SecretCodeDialog(onDismiss: () -> Unit, content: @Composable (sheet: Modifier) -> Unit) {
    val modalHaze = rememberModalHaze(null)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false),
    ) {
        SecureDialogWindow()
        ProtectedSurface(hidesFromAccessibility = true)
        Box(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(
                        if (modalHaze != null) {
                            Modifier.glassBlur(modalHaze)
                        } else {
                            Modifier
                        },
                    )
                    .background(MaterialTheme.colorScheme.background.copy(alpha = WhistleDefaults.SCRIM_ALPHA))
                    .clickable(onClickLabel = stringResource(R.string.backup_action_cancel), onClick = onDismiss),
            )
            val sheetShape = RoundedCornerShape(topStart = Dimensions.modalCornerRadius, topEnd = Dimensions.modalCornerRadius)
            content(
                Modifier
                    .align(Alignment.BottomCenter)
                    .widthIn(max = Dimensions.contentMaxWidth)
                    .fillMaxWidth()
                    .background(color = MaterialTheme.colorScheme.surface, shape = sheetShape)
                    .border(
                        width = Dimensions.borderWidthThin,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = WhistleDefaults.BORDER_ALPHA),
                        shape = sheetShape,
                    )
                    .imePadding()
                    .padding(horizontal = Dimensions.contentPaddingHorizontal, vertical = Dimensions.paddingXLarge),
            )
        }
    }
}

/** What [SecretCodeForm] holds while its activity is recreated; cleared once the form leaves for good. */
internal class SecretCodeDraft : ViewModel() {
    var code by mutableStateOf("")
    var repeat by mutableStateOf("")

    fun clear() {
        code = ""
        repeat = ""
    }
}

/**
 * The two entries of a new secret code and the buttons: used by [SecretCodeSheet] and by the
 * Settings screen. The entries are masked, take digits only and are kept out of the keyboard's
 * dictionary and autocorrect. [onSubmit] gets both as typed; [onCancel] is hidden when null.
 */
@Composable
fun SecretCodeForm(
    error: SecretCodeError?,
    onSubmit: (code: String, repeat: String) -> Unit,
    modifier: Modifier = Modifier,
    onCancel: (() -> Unit)? = null,
    isSaving: Boolean = false,
) {
    val draft = rememberSecretCodeDraft()
    var code by draft::code
    var repeat by draft::repeat
    val canSubmit = !isSaving && code.length >= HiddenCodePolicy.MIN_LENGTH && repeat.isNotEmpty()

    FloatingSheetActions(
        modifier = modifier,
        horizontalPadding = 0.dp,
        buttons = {
            CodeButtons(
                confirmText = stringResource(R.string.secret_code_save),
                canConfirm = canSubmit,
                onConfirm = { onSubmit(code, repeat) },
                onCancel = onCancel,
            )
        },
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Dimensions.spacingMedium),
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Dimensions.textGap),
            ) {
                SecretCodeTitle()
                Text(
                    text = stringResource(R.string.secret_code_explainer),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = WhistleDefaults.SECONDARY_ALPHA),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            NoPersonalizedLearning(enabled = true) {
                Column(verticalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall)) {
                    CodeField(
                        value = code,
                        onValueChange = { code = it.filter(Char::isAsciiDigit).take(HiddenCodePolicy.MAX_LENGTH) },
                        placeholder = stringResource(R.string.secret_code_hint_new),
                        imeAction = ImeAction.Next,
                        modifier = Modifier.liftedOverButton(),
                    )
                    CodeField(
                        value = repeat,
                        onValueChange = { repeat = it.filter(Char::isAsciiDigit).take(HiddenCodePolicy.MAX_LENGTH) },
                        placeholder = stringResource(R.string.secret_code_hint_repeat),
                        imeAction = ImeAction.Done,
                        modifier = Modifier.liftedOverButton(),
                        onDone = { if (canSubmit) onSubmit(code, repeat) },
                    )
                }
            }

            SecretCodeStatus(error)
        }
    }
}

/**
 * The draft of the code sheet in front of the screen. Kept in a ViewModel, not in the saved
 * instance state: a rotation keeps what was typed, a restart does not, and a secret never reaches
 * the Bundle.
 */
@Composable
private fun rememberSecretCodeDraft(): SecretCodeDraft {
    val draft: SecretCodeDraft = viewModel()
    val isChangingConfigurations = rememberIsChangingConfigurations()
    DisposableEffect(draft) {
        onDispose { if (!isChangingConfigurations()) draft.clear() }
    }
    return draft
}

@Composable
private fun SecretCodeTitle() {
    Text(
        text = stringResource(R.string.secret_code_title),
        style = MaterialTheme.typography.titleLarge,
        color = MaterialTheme.colorScheme.onSurface,
        textAlign = TextAlign.Center,
        modifier = Modifier.semantics { heading() },
    )
}

/** As tall with a message as without, so the buttons stay put. */
@Composable
private fun SecretCodeStatus(error: SecretCodeError?) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = Dimensions.minTouchTarget)
            .semantics { liveRegion = LiveRegionMode.Assertive },
        contentAlignment = Alignment.Center,
    ) {
        if (error != null) {
            Text(
                text = stringResource(error.messageRes()),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** The confirm button, and Cancel under it (left out when [onCancel] is null). */
@Composable
private fun CodeButtons(
    confirmText: String,
    canConfirm: Boolean,
    onConfirm: () -> Unit,
    onCancel: (() -> Unit)?,
) {
    GlassButton(
        text = confirmText,
        onClick = { if (canConfirm) onConfirm() },
        fillMaxWidth = true,
        enabled = canConfirm,
        icon = null,
        size = ButtonSize.Medium,
        fitOneLine = true,
    )
    onCancel?.let { cancel ->
        FlatButton(
            text = stringResource(R.string.backup_action_cancel),
            onClick = cancel,
            fillMaxWidth = true,
            size = ButtonSize.Medium,
            fitOneLine = true,
        )
    }
}

@Composable
private fun CodeField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    imeAction: ImeAction,
    modifier: Modifier = Modifier,
    onDone: () -> Unit = {},
) {
    GlassTextField(
        modifier = modifier,
        value = value,
        onValueChange = onValueChange,
        label = placeholder,
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.NumberPassword,
            imeAction = imeAction,
            autoCorrectEnabled = false,
        ),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
    )
}

private fun Char.isAsciiDigit(): Boolean = this in '0'..'9'

@StringRes
private fun SecretCodeError.messageRes(): Int = when (this) {
    SecretCodeError.INVALID -> R.string.secret_code_error_invalid
    SecretCodeError.MISMATCH -> R.string.secret_code_error_mismatch
    SecretCodeError.FAILED -> R.string.secret_code_error_failed
    SecretCodeError.REMOVE_FAILED -> R.string.secret_code_error_remove_failed
}
