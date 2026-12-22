package com.nyx.nyxchat.ui.whistles.start

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.NyxTestTags
import com.nyx.nyxchat.ui.components.ErrorState
import com.nyx.nyxchat.ui.components.FloatingActionArea
import com.nyx.nyxchat.ui.components.FloatingBottomAction
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.GlassTextField
import com.nyx.nyxchat.ui.components.NoPersonalizedLearning
import com.nyx.nyxchat.ui.components.ScrollTitleBar
import com.nyx.nyxchat.ui.components.TitleFade
import com.nyx.nyxchat.ui.components.rememberGone
import com.nyx.nyxchat.ui.components.rememberTitleFade
import com.nyx.nyxchat.ui.components.trackTitle
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.whistles.components.WhistleDefaults
import com.nyx.nyxchat.ui.whistles.openMessageRes
import com.nyx.nyxchat.ui.whistles.organizationMessageRes

/**
 * The form that opens a whistle: an honest account of what this hides, and the first message.
 *
 * The notice comes before the field on purpose. Everything it says is true whether the source
 * reads it or not, but the one moment it can still change a decision is before the text exists.
 */
@Composable
fun StartWhistleScreen(viewModel: StartWhistleViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    StartWhistleContent(
        state = state,
        onBackClick = viewModel::onBackClicked,
        onMessageChange = viewModel::onMessageChanged,
        onSendClick = viewModel::onSendClicked,
        onRetryLoadClick = viewModel::onRetryLoad,
    )
}

/**
 * Stateless body of [StartWhistleScreen].
 */
@Composable
fun StartWhistleContent(
    state: StartWhistleUiState,
    onBackClick: () -> Unit,
    onMessageChange: (String) -> Unit,
    onSendClick: () -> Unit,
    onRetryLoadClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scroll = rememberScrollState()
    val fade = rememberTitleFade()
    val titleGone = fade.rememberGone(scroll)
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        ScrollTitleBar(
            title = stringResource(R.string.whistles_start_title),
            titleGone = titleGone,
            onBack = onBackClick,
            padding = PaddingValues(Dimensions.spacingSmall),
        )

        // Send floats over the form, which scrolls under it with no band of its own
        FloatingBottomAction(
            modifier = Modifier.weight(1f),
            showButton = state.showForm,
            button = { buttonModifier -> SendButton(state = state, onSendClick = onSendClick, modifier = buttonModifier) },
        ) {
            when {
                state.isLoadingOrganization -> StartWhistleLoading()
                state.showLoadError -> StartWhistleLoadError(state = state, onRetryClick = onRetryLoadClick)
                else -> StartWhistleForm(
                    state = state,
                    scroll = scroll,
                    fade = fade,
                    onMessageChange = onMessageChange,
                )
            }
        }
    }
}

@Composable
private fun FloatingActionArea.StartWhistleForm(
    state: StartWhistleUiState,
    scroll: ScrollState,
    fade: TitleFade,
    onMessageChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(horizontal = Dimensions.contentPaddingHorizontal),
        verticalArrangement = Arrangement.spacedBy(Dimensions.spacingLarge),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(Dimensions.pinTitleSubtitleGap)) {
            Text(
                text = stringResource(R.string.whistles_start_title),
                style = MaterialTheme.typography.displayMedium,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.trackTitle(fade).semantics { heading() },
            )

            Text(
                text = stringResource(R.string.whistles_start_subtitle, state.organizationName),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onBackground.copy(
                    alpha = WhistleDefaults.SECONDARY_ALPHA,
                ),
            )
        }

        AnonymityNotice()

        MessageField(
            state = state,
            onMessageChange = onMessageChange,
            modifier = Modifier.liftedOverButton(),
        )

        state.sendError?.let { error ->
            Text(
                text = stringResource(error.openMessageRes()),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
            )
        }

        if (!state.organizationActive) {
            Text(
                text = stringResource(R.string.whistles_org_inactive_explanation),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onBackground.copy(
                    alpha = WhistleDefaults.SECONDARY_ALPHA,
                ),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        Spacer(modifier = Modifier.height(buttonHeight + Dimensions.paddingLarge))
    }
}

/**
 * What Whistles actually hides, stated plainly.
 *
 * The third paragraph is the one that costs something to say: the mediator can link a device to
 * the organisation it whistled to. `docs/protocols/whistles.md`, "Handshake messages" says to state it without softening, so it
 * sits in the same card as the reassuring parts rather than behind a "learn more".
 */
@Composable
private fun AnonymityNotice(modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(Dimensions.cornerRadiusXLarge)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = WhistleDefaults.SURFACE_ALPHA),
                shape = shape,
            )
            .border(
                width = Dimensions.borderWidthThin,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = WhistleDefaults.BORDER_ALPHA),
                shape = shape,
            )
            .padding(Dimensions.paddingMedium),
        verticalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
    ) {
        Text(
            text = stringResource(R.string.whistles_anonymity_notice_title),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.semantics { heading() },
        )

        Text(
            text = stringResource(R.string.whistles_anonymity_notice),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = WhistleDefaults.SECONDARY_ALPHA),
        )
    }
}

/**
 * The first message, and whatever is wrong with it.
 *
 * There is no running character counter: the limit is far above any real first message, so a
 * line saying so shows only once the text passes it (Send is disabled then).
 */
@Composable
private fun MessageField(
    state: StartWhistleUiState,
    onMessageChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val label = stringResource(R.string.whistles_start_first_message_label)
    val hint = stringResource(R.string.whistles_start_first_message_hint)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground,
        )

        // Two requests to the keyboard, both needed. NoPersonalizedLearning sets
        // `EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING`, the flag that keeps the whistle out
        // of the keyboard's dictionary and history (Gboard honours it). On the field,
        // `autoCorrectEnabled = false` leaves `InputType.TYPE_TEXT_FLAG_AUTO_CORRECT` off and
        // suggestions on: a weaker hint that some keyboards read instead. Both are requests,
        // so a keyboard that honours neither can still learn the text.
        NoPersonalizedLearning {
            GlassTextField(
                value = state.message,
                onValueChange = onMessageChange,
                label = hint,
                description = label,
                fieldModifier = Modifier.testTag(NyxTestTags.START_WHISTLE_MESSAGE),
                minLines = MESSAGE_MIN_LINES,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences,
                    autoCorrectEnabled = false,
                ),
            )
        }

        // Over the limit Send is disabled, so the reason shows as soon as the text passes it
        val validation = if (state.isOverLimit) StartWhistleValidation.TOO_LONG else state.validation
        validation?.let { validation ->
            Text(
                text = when (validation) {
                    StartWhistleValidation.EMPTY -> stringResource(R.string.whistles_start_error_empty)
                    StartWhistleValidation.TOO_LONG -> stringResource(
                        R.string.whistles_start_error_too_long,
                        state.maxCharacters,
                    )
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                // Raised by pressing Send, which moves focus nowhere — without this the reason
                // the message did not go is never spoken.
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
            )
        }
    }
}

/** Send; whatever stopped the last attempt shows above the form's end, where the next try starts. */
@Composable
private fun SendButton(
    state: StartWhistleUiState,
    onSendClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    GlassButton(
        text = if (state.isSending) {
            stringResource(R.string.whistles_start_sending)
        } else {
            stringResource(R.string.whistles_start_send)
        },
        onClick = onSendClick,
        enabled = state.canSend,
        fillMaxWidth = true,
        icon = null,
        modifier = modifier.testTag(NyxTestTags.START_WHISTLE_SEND),
        size = ButtonSize.Medium,
    )
}

@Composable
private fun StartWhistleLoading(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        CircularProgressIndicator(
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = WhistleDefaults.SECONDARY_ALPHA),
        )
    }
}

@Composable
private fun StartWhistleLoadError(
    state: StartWhistleUiState,
    onRetryClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val error = state.loadError ?: return

    ErrorState(
        title = stringResource(R.string.error_state_org_title),
        message = stringResource(error.organizationMessageRes()),
        onRetry = onRetryClick.takeIf { error.isRetryable },
        modifier = modifier,
    )
}

/** Room for a first message of a few sentences before the field scrolls. */
private const val MESSAGE_MIN_LINES = 6
