package com.nyx.nyxchat.ui.welcome.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.tracked
import kotlinx.coroutines.delay

data class SecurityFeature(
    val username: String,
    val message: String,
    val time: String,
)

/** The most items the carousel shows at once. */
private const val MAX_VISIBLE_ITEMS = 10
private const val MIN_VISIBLE_ITEMS = 3
private val ItemHeight = 64.dp
private val ItemSpacing = 12.dp

/** The fade at the top and at the bottom, so every item between them shows in full. */
private val FadeHeight = 48.dp

/** The carousel's height for [room]: as many whole items as fit, three at least, so none is cut by the edge. */
internal fun fittedCarouselHeight(room: Dp): Dp {
    val pitch = ItemHeight + ItemSpacing
    val fits = ((room + ItemSpacing) / pitch).toInt()
    return pitch * fits.coerceIn(MIN_VISIBLE_ITEMS, MAX_VISIBLE_ITEMS) - ItemSpacing
}

/**
 * Auto-scrolling security feature carousel with disabled user interaction
 * Shows encrypted message previews with a gradient overlay, as many whole ones as [room] holds
 */
@Composable
fun SecurityFeatureCarousel(
    room: Dp,
    modifier: Modifier = Modifier,
    features: List<SecurityFeature> = defaultSecurityFeatures(),
) {
    // The action bar's top gap counts as room too: the bottom fade already ends in the background
    // there, so a carousel reaching into it still stops short of the button
    val height = fittedCarouselHeight(room + Dimensions.sectionGap)
    val fade = (FadeHeight / height).coerceAtMost(0.5f)
    val listState = rememberLazyListState()

    // Endless loop: one item further every two seconds. The list is as long as an Int allows and
    // composes only the rows on screen, so it never reaches an end to jump back from
    LaunchedEffect(Unit) {
        var index = 0
        while (true) {
            delay(2000)
            index++
            listState.animateScrollToItem(index)
        }
    }

    // Decorative marketing chrome: the "messages" are rows of asterisks standing in for
    // ciphertext, so an unmerged tree makes TalkBack read "star star star" ten times over and
    // announce a scroll it cannot control. `clearAndSetSemantics` collapses the whole carousel
    // into one sentence describing what it depicts.
    val carouselDescription = stringResource(R.string.welcome_carousel_description)

    Box(
        modifier = modifier
            // Reports at most [room], so the page does not grow; the rest draws over the bar's gap
            .layout { measurable, constraints ->
                val full = height.roundToPx()
                val placeable = measurable.measure(constraints.copy(minHeight = full, maxHeight = full))
                layout(placeable.width, minOf(full, room.roundToPx())) { placeable.place(0, 0) }
            }
            .fillMaxWidth()
            .clearAndSetSemantics { contentDescription = carouselDescription },
    ) {
        // LazyColumn list content with disabled user interaction
        LazyColumn(
            state = listState,
            userScrollEnabled = false, // Disable user scrolling completely
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(ItemSpacing),
        ) {
            items(count = Int.MAX_VALUE) { index ->
                SecurityFeatureItem(
                    feature = features[index % features.size],
                    modifier = Modifier.height(ItemHeight),
                )
            }
        }

        // Gradient overlay
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    brush = Brush.verticalGradient(
                        0f to NyxTheme.colors.background,
                        fade to NyxTheme.colors.background.copy(alpha = 0f),
                        1f - fade to NyxTheme.colors.background.copy(alpha = 0f),
                        1f to NyxTheme.colors.background,
                    ),
                ),
        )
    }
}

@Composable
private fun SecurityFeatureItem(
    feature: SecurityFeature,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Anonymous avatar with encrypted pattern
        Icon(
            painter = painterResource(id = R.drawable.anonymous_avatar),
            // Decorative; the carousel root above owns the one description for this whole mock.
            contentDescription = null,
            modifier = Modifier.size(56.dp),
            // The drawable's paths carry their own alpha; the content colour keeps them visible on either theme.
            tint = NyxTheme.colors.content,
        )

        // Message content
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.Center,
        ) {
            // Username
            Text(
                text = feature.username,
                fontFamily = BricolageGrotesque,
                fontSize = 16.sp,
                color = NyxTheme.colors.contentSecondary,
                letterSpacing = tracked((-0.8).sp),
                fontWeight = FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            // Encrypted message preview
            Text(
                text = feature.message,
                fontFamily = androidx.compose.ui.text.font.FontFamily.Default,
                fontSize = 14.sp,
                color = NyxTheme.colors.contentHint,
                fontWeight = FontWeight.Light,
                maxLines = 1,
            )
        }

        Text(
            text = feature.time,
            fontFamily = androidx.compose.ui.text.font.FontFamily.Default,
            fontSize = 12.sp,
            color = NyxTheme.colors.contentHint,
            fontWeight = FontWeight.Light,
        )
    }
}

@Composable
private fun defaultSecurityFeatures(): List<SecurityFeature> = listOf(
    SecurityFeature(
        username = stringResource(R.string.security_username_newsdesk),
        message = "******** *** ******** *********",
        time = "19:45",
    ),
    SecurityFeature(
        username = stringResource(R.string.security_username_detective),
        message = "******* *** ** ** * ***** ***",
        time = "11:52",
    ),
    SecurityFeature(
        username = stringResource(R.string.security_username_patriot),
        message = "*** ** ** ***",
        time = "09:49",
    ),
    SecurityFeature(
        username = stringResource(R.string.security_username_tips),
        message = "******** **** ******* **",
        time = "08:32",
    ),
    SecurityFeature(
        username = stringResource(R.string.security_username_deepthroat),
        message = "*** ******** ** ****",
        time = "15:18",
    ),
    SecurityFeature(
        username = stringResource(R.string.security_username_support),
        message = "******* ********** ****",
        time = "14:22",
    ),
    SecurityFeature(
        username = stringResource(R.string.security_username_investigative),
        message = "** *** ******* *********",
        time = "12:33",
    ),
    SecurityFeature(
        username = stringResource(R.string.security_username_seeker),
        message = "******** ** *** *****",
        time = "10:17",
    ),
    SecurityFeature(
        username = stringResource(R.string.security_username_filmmaker),
        message = "*** *** ******* ****",
        time = "16:41",
    ),
    SecurityFeature(
        username = stringResource(R.string.security_username_insider),
        message = "******* *** ********",
        time = "07:28",
    ),
)

@Preview
@Composable
fun SecurityFeatureCarouselPreview() {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(NyxTheme.colors.background)
            .padding(20.dp),
    ) {
        SecurityFeatureCarousel(room = 300.dp)
    }
}
