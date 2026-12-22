package com.nyx.nyxchat.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.icons.NyxGlyph
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.theme.Dimensions
import dev.chrisbanes.haze.HazeState

/**
 * Opacities that separate a selected tab from an unselected one.
 *
 * Selected and unselected differed only by icon fill (outlined vs filled) at an identical tint,
 * which is a shape-only cue: invisible to anyone who cannot resolve the 26dp glyph, and invisible
 * in a greyscale or low-vision view. The alphas ride on `MaterialTheme.colorScheme.onSurface`, so
 * the bar follows the theme rather than pinning white.
 */
private object BottomNavDefaults {
    /** The current tab, at full strength. Matches the previous flat white for every tab. */
    const val SELECTED_ALPHA = 1f

    /** The tabs you are not on. Same value as `SettingsDefaults.SUPPORTING_ALPHA`. */
    const val UNSELECTED_ALPHA = 0.6f
}

/** Pill progress for one tab: horizontal [scale] of the pill and its [alpha]. */
internal data class NavPillTarget(val scale: Float, val alpha: Float)

internal fun navPillTarget(selected: Boolean): NavPillTarget = if (selected) NavPillTarget(scale = 1f, alpha = 1f) else NavPillTarget(scale = 0f, alpha = 0f)

/**
 * Radius of the circle that reveals the filled icon over the outline one: it grows from the
 * centre, with the pill's progress, to half the icon's diagonal, where the whole icon shows.
 */
internal fun fillRevealRadius(progress: Float, iconSide: Float): Float = progress.coerceAtLeast(0f) * iconSide * kotlin.math.sqrt(2f) / 2f

private class RevealCircle(private val progress: () -> Float) : Shape {
    override fun createOutline(size: androidx.compose.ui.geometry.Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val r = fillRevealRadius(progress(), size.width)
        val c = Offset(size.width / 2, size.height / 2)
        return Outline.Rounded(androidx.compose.ui.geometry.RoundRect(Rect(c, r), CornerRadius(r)))
    }
}

/**
 * The selection pill, with the shape and motion of Material 3's `NavigationBarItem` indicator as
 * Signal Android uses it: 56x32dp full-round, grown from its centre by a spring (damping 0.9,
 * stiffness 1400) while it fades by a spring (damping 1.0, stiffness 1600).
 */
internal object NavPillDefaults {
    val Width = 56.dp
    val Height = 32.dp
    const val SIZE_DAMPING = 0.9f
    const val SIZE_STIFFNESS = 1400f
    const val ALPHA_DAMPING = 1f
    const val ALPHA_STIFFNESS = 1600f

    /** On-surface at low alpha, so it reads in light and dark. */
    const val COLOR_ALPHA = 0.12f
}

enum class BottomNavItem(
    val titleResId: Int,
    val selectedIcon: NyxGlyph,
    val unselectedIcon: NyxGlyph,
) {
    CHATS(R.string.nav_chats, NyxIcons.MessageCircleFilled, NyxIcons.MessageCircle),
    WHISTLES(R.string.nav_whistles, NyxIcons.BellSchoolFilled, NyxIcons.BellSchool),
    CALLS(R.string.nav_calls, NyxIcons.PhoneFilled, NyxIcons.Phone),
    SETTINGS(R.string.nav_settings, NyxIcons.SettingsFilled, NyxIcons.Settings),
}

/**
 * @param badgeCount unread messages across active, unmuted conversations. Zero hides the badge.
 */
@Composable
fun BottomNavigation(
    currentScreen: BottomNavItem,
    onNavigate: (BottomNavItem) -> Unit,
    modifier: Modifier = Modifier,
    badgeCount: Int = 0,
    modalHazeState: HazeState? = null,
    isModalActive: Boolean = false,
    systemBarInset: Dp = 0.dp,
) {
    // Navigation bar content with semi-transparent background. [systemBarInset] is the
    // system navigation bar under it: the glass runs on under the gesture handle to the screen's
    // edge, and the tabs sit above it.
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = Dimensions.bottomNavHeight)
            .glassFill(RectangleShape, rim = false)
            .padding(bottom = systemBarInset)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Chats tab with badge
        BottomNavItemView(
            item = BottomNavItem.CHATS,
            isSelected = currentScreen == BottomNavItem.CHATS,
            onClick = { onNavigate(BottomNavItem.CHATS) },
            modifier = Modifier.weight(1f),
            badgeCount = badgeCount,
            modalHazeState = modalHazeState,
            isModalActive = isModalActive,
        )

        // Whistles tab
        BottomNavItemView(
            item = BottomNavItem.WHISTLES,
            isSelected = currentScreen == BottomNavItem.WHISTLES,
            onClick = { onNavigate(BottomNavItem.WHISTLES) },
            modifier = Modifier.weight(1f),
            modalHazeState = modalHazeState,
            isModalActive = isModalActive,
        )

        // Calls tab
        BottomNavItemView(
            item = BottomNavItem.CALLS,
            isSelected = currentScreen == BottomNavItem.CALLS,
            onClick = { onNavigate(BottomNavItem.CALLS) },
            modifier = Modifier.weight(1f),
            modalHazeState = modalHazeState,
            isModalActive = isModalActive,
        )

        // Settings tab
        BottomNavItemView(
            item = BottomNavItem.SETTINGS,
            isSelected = currentScreen == BottomNavItem.SETTINGS,
            onClick = { onNavigate(BottomNavItem.SETTINGS) },
            modifier = Modifier.weight(1f),
            modalHazeState = modalHazeState,
            isModalActive = isModalActive,
        )
    }
}

@Composable
private fun BottomNavItemView(
    item: BottomNavItem,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    badgeCount: Int = 0,
    modalHazeState: HazeState? = null,
    isModalActive: Boolean = false,
) {
    val contentColor = MaterialTheme.colorScheme.onSurface.copy(
        alpha = if (isSelected) {
            BottomNavDefaults.SELECTED_ALPHA
        } else {
            BottomNavDefaults.UNSELECTED_ALPHA
        },
    )

    val pill = navPillTarget(isSelected)
    val pillScale by animateFloatAsState(
        targetValue = pill.scale,
        animationSpec = spring(NavPillDefaults.SIZE_DAMPING, NavPillDefaults.SIZE_STIFFNESS),
        label = "navPillScale",
    )
    val pillAlpha by animateFloatAsState(
        targetValue = pill.alpha,
        animationSpec = spring(NavPillDefaults.ALPHA_DAMPING, NavPillDefaults.ALPHA_STIFFNESS),
        label = "navPillAlpha",
    )
    val pillColor = MaterialTheme.colorScheme.onSurface.copy(alpha = NavPillDefaults.COLOR_ALPHA)

    Box(
        modifier = modifier
            // Ordered the way Material 3's own IconButton does it: the minimum-size modifier
            // sits outside so it can widen the touch bounds around whatever it wraps.
            .minimumInteractiveComponentSize()
            // `selectable` with Role.Tab hands the screen reader both the action and the
            // selected/unselected state; a plain `clickable` announces neither.
            .selectable(
                selected = isSelected,
                role = Role.Tab,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier.then(
                if (isModalActive && modalHazeState != null) {
                    Modifier.glassBlur(modalHazeState)
                } else {
                    Modifier
                },
            ),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            // Icon with badge overlay
            // The badge overlaps the icon, so its ring frosts the icon as every glass ring does
            GlassScene {
                Box(
                    modifier = Modifier
                        .size(Dimensions.iconSizeMedium)
                        .drawBehind {
                            val width = NavPillDefaults.Width.toPx() * pillScale.coerceAtLeast(0f)
                            val height = NavPillDefaults.Height.toPx()
                            drawRoundRect(
                                color = pillColor,
                                topLeft = Offset((size.width - width) / 2, (size.height - height) / 2),
                                size = Size(width, height),
                                cornerRadius = CornerRadius(height / 2),
                                alpha = pillAlpha.coerceIn(0f, 1f),
                            )
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    GlassBackdrop {
                        NyxIcon(
                            glyph = item.unselectedIcon,
                            // The label below spells out the tab name; describing the icon too would
                            // make every tab announce itself twice.
                            contentDescription = null,
                            modifier = Modifier.size(Dimensions.iconSizeMedium),
                            tint = contentColor,
                        )
                        // The filled icon is uncovered by a circle growing from the centre, in step with the pill.
                        NyxIcon(
                            glyph = item.selectedIcon,
                            contentDescription = null,
                            modifier = Modifier
                                .size(Dimensions.iconSizeMedium)
                                .clip(RevealCircle { pillScale }),
                            tint = contentColor,
                        )
                    }

                    // Badge - positioned in upper right corner of the icon
                    if (badgeCount > 0) {
                        BadgeCount(
                            count = badgeCount,
                            // Pinned to the icon's corner, as on iOS: the badge must not widen the box.
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .offset(x = 10.dp, y = (-6).dp)
                                .wrapContentSize(Alignment.TopEnd, unbounded = true),
                        )
                    }
                }
            }

            // Label
            Text(
                text = stringResource(item.titleResId),
                color = contentColor,
                fontSize = 10.sp,
                // Set, so the label does not take the tall line of the inherited text style
                lineHeight = 12.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}
