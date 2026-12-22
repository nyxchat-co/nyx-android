package com.nyx.nyxchat.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.settings.components.SettingsDefaults
import com.nyx.nyxchat.ui.theme.Dimensions
import kotlin.math.roundToInt

/**
 * Where the large title of a [ScreenTitle] ends, measured in the scrolling content, so a bar can tell when the
 * title has gone fully behind it.
 */
@Stable
class TitleFade {
    internal var titleBottom by mutableIntStateOf(Int.MAX_VALUE)
}

@Composable
fun rememberTitleFade(): TitleFade = remember { TitleFade() }

/** Marks the large title that [fade] follows; it must be the first thing in the scrolling content. */
fun Modifier.trackTitle(fade: TitleFade): Modifier = onGloballyPositioned { fade.titleBottom = (it.positionInParent().y + it.size.height).roundToInt() }

/** True once the [ScreenTitle] in the first position of a column has scrolled fully out of sight. */
@Composable
fun TitleFade.rememberGone(scroll: ScrollState): Boolean {
    val gone by remember(scroll) { derivedStateOf { scroll.value >= titleBottom } }
    return gone
}

/** [rememberGone] for a lazy list whose first item holds the [ScreenTitle]. */
@Composable
fun TitleFade.rememberGone(list: LazyListState): Boolean {
    val gone by remember(list) {
        derivedStateOf { list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset >= titleBottom }
    }
    return gone
}

/**
 * The thin bar of a screen with a back arrow, as tall as the arrow row of the old header. The large title scrolls
 * away under it; once [titleGone] the same title fades in beside the arrow. [padding] is the bar's own, for a screen
 * whose arrow sits elsewhere. The background is the screen's, so scrolled content never shows through. The small
 * title stays out of the semantics until the large one is off screen, or TalkBack would read it twice.
 */
@Composable
fun ScrollTitleBar(
    title: String,
    titleGone: Boolean,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    padding: PaddingValues = PaddingValues(
        start = Dimensions.contentPaddingHorizontal,
        top = Dimensions.spacingMedium,
        end = Dimensions.contentPaddingHorizontal,
    ),
) {
    val alpha by animateFloatAsState(
        targetValue = if (titleGone) 1f else 0f,
        animationSpec = if (rememberMotionReduced()) snap() else tween(TITLE_FADE_MILLIS),
        label = "scrollTitleAlpha",
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.background)
            .padding(padding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack, modifier = Modifier.semantics { role = Role.Button }) {
            NyxIcon(
                glyph = NyxIcons.ChevronLeft,
                contentDescription = stringResource(R.string.settings_content_desc_back),
                modifier = Modifier.size(Dimensions.iconSizeMedium),
                tint = MaterialTheme.colorScheme.onBackground,
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onBackground,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .padding(start = Dimensions.spacingSmall)
                .graphicsLayer { this.alpha = alpha }
                .then(if (titleGone) Modifier else Modifier.clearAndSetSemantics {}),
        )
    }
}

/**
 * The large title and quieter subtitle, the first thing in the scrolling content. With [hasBack] they sit under
 * the [ScrollTitleBar]; without an arrow there is no bar, so the whole block, top gap included, scrolls.
 */
@Composable
fun ScreenTitle(
    title: String,
    fade: TitleFade,
    hasBack: Boolean,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
) {
    Column(modifier = modifier.fillMaxWidth().padding(bottom = Dimensions.spacingMedium)) {
        Spacer(
            modifier = Modifier.height(
                if (hasBack) Dimensions.spacingSmall else Dimensions.spacingMedium + Dimensions.spacingLarge,
            ),
        )
        Text(
            text = title,
            style = MaterialTheme.typography.displayMedium,
            color = MaterialTheme.colorScheme.onBackground,
            modifier = Modifier.trackTitle(fade).semantics { heading() },
        )
        if (subtitle != null) {
            Spacer(modifier = Modifier.height(Dimensions.textGapTight))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = SettingsDefaults.SECONDARY_ALPHA),
            )
        }
    }
}

private const val TITLE_FADE_MILLIS = 150
