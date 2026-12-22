package com.nyx.nyxchat.ui.chat.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.chat.FloatingDate

private const val PILL_FADE_IN_MS = 120
private const val PILL_FADE_OUT_MS = 300

/**
 * The date of the topmost message, in a glass pill at the top of the list while it scrolls. It fades in
 * with the scroll and out after it ([com.nyx.nyxchat.ui.chat.floatingDateVisible]); the date
 * separators in the list stay. It is drawn over the blur source, never inside it. A screen reader skips it: the separator says the same where it is.
 */
@Composable
internal fun FloatingDatePill(date: FloatingDate?, visible: Boolean, modifier: Modifier = Modifier) {
    AnimatedVisibility(
        visible = visible && date != null,
        modifier = modifier,
        enter = fadeIn(tween(PILL_FADE_IN_MS)),
        exit = fadeOut(tween(PILL_FADE_OUT_MS)),
    ) {
        Text(
            text = date?.text().orEmpty(),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier
                .clearAndSetSemantics {}
                .datePill(),
        )
    }
}

@Composable
internal fun FloatingDate.text(): String = when (this) {
    FloatingDate.Today -> stringResource(R.string.chat_date_today)
    FloatingDate.Yesterday -> stringResource(R.string.chat_date_yesterday)
    is FloatingDate.Text -> value
}
