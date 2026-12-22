package com.nyx.nyxchat.ui.storage

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.storage.AutoDeletePeriod
import com.nyx.nyxchat.domain.storage.MediaAge
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.SelectionMark
import com.nyx.nyxchat.ui.inapp.LocalInAppNotifier
import com.nyx.nyxchat.ui.inapp.NoticeText
import com.nyx.nyxchat.ui.inapp.NoticeTone
import com.nyx.nyxchat.ui.inapp.NyxNotice
import com.nyx.nyxchat.ui.platform.formatFileSize
import com.nyx.nyxchat.ui.settings.components.SettingsDefaults
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.utils.rememberPlatformContext

/** A byte count the way the rest of Android writes it: "12 MB". */
@Composable
internal fun formatBytes(bytes: Long): String = formatFileSize(rememberPlatformContext(), bytes)

/** One option of a [ChoiceSheet]. */
data class Choice<T>(val value: T, val label: String)

/**
 * A bottom sheet that picks exactly one of a few options, shaped like the lock-timeout sheet: the
 * same chrome, the same selection mark, announced as one radio group.
 */
@Composable
fun <T> ChoiceSheet(
    title: String,
    choices: List<Choice<T>>,
    selected: T?,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BottomSheetModal(title = title, onDismiss = onDismiss, modifier = modifier) {
        ChoiceOptions(choices = choices, selected = selected, onSelect = onSelect)
    }
}

/** The options of a [ChoiceSheet], one radio button each; apart from the sheet so its semantics can be read without the sheet's window. */
@Composable
internal fun <T> ChoiceOptions(
    choices: List<Choice<T>>,
    selected: T?,
    onSelect: (T) -> Unit,
) {
    val selectedLabel = stringResource(R.string.settings_lock_timeout_selected)
    val notSelectedLabel = stringResource(R.string.settings_lock_timeout_not_selected)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .selectableGroup(),
        verticalArrangement = Arrangement.spacedBy(Dimensions.spacingXSmall),
    ) {
        choices.forEach { choice ->
            val isSelected = choice.value == selected
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .selectable(selected = isSelected, role = Role.RadioButton, onClick = { onSelect(choice.value) })
                    .semantics { stateDescription = if (isSelected) selectedLabel else notSelectedLabel }
                    .background(
                        color = if (isSelected) MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.SURFACE_ALPHA) else Color.Transparent,
                        shape = RoundedCornerShape(Dimensions.cornerRadiusLarge),
                    )
                    .defaultMinSize(minHeight = Dimensions.minTouchTarget)
                    .padding(horizontal = Dimensions.settingsRowHorizontalPadding),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = choice.label,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface.copy(
                        alpha = if (isSelected) SettingsDefaults.LABEL_ALPHA else SettingsDefaults.SECONDARY_ALPHA,
                    ),
                )
                SelectionMark(selected = isSelected)
            }
        }
    }
}

/**
 * The confirmation every deleting action asks: what will happen, then, always, that it is only this
 * phone ("Only from this phone. Others in the chat keep their copies.").
 */
@Composable
fun StorageConfirmSheet(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BottomSheetModal(title = title, onDismiss = onDismiss, modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Dimensions.spacingSmall),
            verticalArrangement = Arrangement.spacedBy(Dimensions.spacingMedium),
        ) {
            Column(
                modifier = Modifier.padding(bottom = Dimensions.sectionGap - Dimensions.spacingMedium),
                verticalArrangement = Arrangement.spacedBy(Dimensions.paragraphGap),
            ) {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.SECONDARY_ALPHA),
                )
                Text(
                    text = stringResource(R.string.storage_confirm_only_here),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            GlassButton(
                text = confirmLabel,
                onClick = onConfirm,
                fillMaxWidth = true,
                icon = null,
                size = ButtonSize.Medium,
            )
            FlatButton(
                text = stringResource(R.string.storage_confirm_cancel),
                onClick = onDismiss,
                fillMaxWidth = true,
                size = ButtonSize.Medium,
            )
        }
    }
}

@StringRes
internal fun MediaAge.labelRes(): Int = when (this) {
    MediaAge.DAYS_30 -> R.string.storage_age_30_days
    MediaAge.DAYS_90 -> R.string.storage_age_90_days
    MediaAge.YEAR_1 -> R.string.storage_age_1_year
    MediaAge.ALL -> R.string.storage_age_all
}

@StringRes
internal fun AutoDeletePeriod.labelRes(): Int = when (this) {
    AutoDeletePeriod.OFF -> R.string.storage_auto_delete_off
    AutoDeletePeriod.DAYS_30 -> R.string.storage_age_30_days
    AutoDeletePeriod.DAYS_90 -> R.string.storage_age_90_days
    AutoDeletePeriod.YEAR_1 -> R.string.storage_age_1_year
}

/** Tells the user how the action that just finished ended, once, and clears [notice] from the state. */
@Composable
internal fun StorageNoticeEffect(notice: StorageNotice?, onShown: () -> Unit) {
    val notifier = LocalInAppNotifier.current
    val removed = (notice as? StorageNotice.MediaRemoved)?.let { formatBytes(it.bytes) }
    LaunchedEffect(notice) {
        val title = when (notice) {
            null -> return@LaunchedEffect
            is StorageNotice.MediaRemoved -> NoticeText(R.string.storage_result_media_removed, listOfNotNull(removed))
            StorageNotice.NothingToRemove -> NoticeText(R.string.storage_result_nothing_to_remove)
            StorageNotice.ChatCleared -> NoticeText(R.string.storage_result_chat_cleared)
            StorageNotice.Failed -> NoticeText(R.string.storage_error_generic)
        }
        val tone = if (notice == StorageNotice.Failed) NoticeTone.Error else NoticeTone.Success
        notifier.show(NyxNotice(tone, title))
        onShown()
    }
}

/** The body of the "Delete media" confirmation for [age]. */
@Composable
internal fun mediaConfirmMessage(age: MediaAge): String = if (age == MediaAge.ALL) {
    stringResource(R.string.storage_confirm_media_body_all)
} else {
    stringResource(R.string.storage_confirm_media_body_age, stringResource(age.labelRes()))
}
