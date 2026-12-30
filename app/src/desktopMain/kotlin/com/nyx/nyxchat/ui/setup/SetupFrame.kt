package com.nyx.nyxchat.ui.setup

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.rememberMotionReduced
import com.nyx.nyxchat.ui.icons.NyxGlyph
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Inter
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.tracked

/** The size of the window while this computer is being set up. */
val SetupWindowWidth = 640.dp
val SetupWindowHeight = 480.dp

/** The room kept free at the top of a step, for window buttons that lie over the content. */
val LocalSetupTopInset = staticCompositionLocalOf { 0.dp }

internal val SetupGutter = 24.dp
private val FooterHeight = 50.dp
private val FooterBottom = 6.dp
private val FooterTarget = 44.dp

internal val SetupBody = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 22.sp)
internal val SetupCaption = TextStyle(fontFamily = Inter, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 20.sp)

/**
 * One step of the setup window: [content] in the middle of the room above the [footer]. A long translation or a large font
 * makes it scroll, and the footer stays.
 */
@Composable
internal fun SetupFrame(
    modifier: Modifier = Modifier,
    gutter: Dp = SetupGutter,
    footer: @Composable RowScope.() -> Unit = {},
    content: @Composable () -> Unit,
) {
    Column(modifier.fillMaxSize().background(NyxTheme.colors.background).padding(top = LocalSetupTopInset.current)) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .heightIn(min = maxHeight)
                    .padding(horizontal = gutter),
                contentAlignment = Alignment.Center,
            ) { content() }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = FooterHeight)
                .padding(start = gutter, end = gutter, bottom = FooterBottom),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) { footer() }
    }
}

/** The title of a step with the line under it. */
@Composable
internal fun SetupHeading(title: String, text: String, modifier: Modifier = Modifier, textWidth: Dp = 380.dp) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SetupTitle(title, textAlign = TextAlign.Center)
        Text(
            text = text,
            style = SetupBody,
            color = NyxTheme.colors.contentSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(max = textWidth),
        )
    }
}

@Composable
internal fun SetupTitle(title: String, modifier: Modifier = Modifier, textAlign: TextAlign = TextAlign.Start) {
    Text(
        text = title,
        style = MaterialTheme.typography.displayMedium.tracked(),
        color = NyxTheme.colors.content,
        textAlign = textAlign,
        modifier = modifier.semantics { heading() },
    )
}

/** A quiet action at the bottom of the window, with [leading] before its label or [trailing] after it. */
@Composable
internal fun SetupTextButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leading: NyxGlyph? = null,
    trailing: NyxGlyph? = null,
    onClickLabel: String? = null,
) {
    Row(
        modifier = modifier
            .clickable(role = Role.Button, onClickLabel = onClickLabel, onClick = onClick)
            .defaultMinSize(minHeight = FooterTarget),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        val tint = NyxTheme.colors.contentSecondary
        leading?.let { NyxIcon(glyph = it, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp)) }
        Text(text = text, style = SetupCaption, color = tint)
        trailing?.let { NyxIcon(glyph = it, contentDescription = null, tint = tint, modifier = Modifier.size(14.dp)) }
    }
}

/** The way on from a step, at the end of its footer, with the reason beside it when the step [error]s. */
@Composable
internal fun RowScope.SetupContinue(text: String, onClick: () -> Unit, enabled: Boolean = true, error: String = "") {
    Text(
        text = error,
        style = SetupCaption,
        color = NyxTheme.colors.errorTextSoft,
        textAlign = TextAlign.End,
        modifier = Modifier.weight(1f).padding(end = 16.dp).semantics { liveRegion = LiveRegionMode.Polite },
    )
    GlassButton(text = text, onClick = onClick, size = ButtonSize.Window, icon = null, enabled = enabled, modifier = Modifier.padding(bottom = 12.dp))
}

/** Three quarters of a ring that turns, in the colour of the text. */
@Composable
internal fun SetupSpinner(size: Dp, modifier: Modifier = Modifier) {
    val angle = if (rememberMotionReduced()) {
        0f
    } else {
        val turn by rememberInfiniteTransition().animateFloat(0f, FULL_TURN, infiniteRepeatable(tween(TURN_MILLIS, easing = LinearEasing)))
        turn
    }
    val color = NyxTheme.colors.content
    Canvas(modifier.size(size).rotate(angle)) {
        val stroke = this.size.minDimension * STROKE_SHARE
        val inset = this.size.minDimension * INSET_SHARE
        drawArc(
            color = color,
            startAngle = -QUARTER_TURN,
            sweepAngle = FULL_TURN - QUARTER_TURN,
            useCenter = false,
            topLeft = Offset(inset, inset),
            size = Size(this.size.width - 2 * inset, this.size.height - 2 * inset),
            style = Stroke(stroke, cap = StrokeCap.Round),
        )
    }
}

private const val FULL_TURN = 360f
private const val QUARTER_TURN = 90f
private const val TURN_MILLIS = 1000
private const val STROKE_SHARE = 2.5f / 24f
private const val INSET_SHARE = 3f / 24f
