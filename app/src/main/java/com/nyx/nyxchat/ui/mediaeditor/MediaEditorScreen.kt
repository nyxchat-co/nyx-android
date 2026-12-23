package com.nyx.nyxchat.ui.mediaeditor

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.icons.NyxGlyph
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.inapp.LocalInAppNotifier
import com.nyx.nyxchat.ui.inapp.NoticeTone
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.NyxTheme
import kotlin.math.roundToInt

/**
 * The editor of a pending photo, full screen over the chat (`docs/protocols/attachments.md`): crop and rotate, a pen, and a blur brush that pixelates
 * the picture itself. The top bar has the close control, undo once there is something to take
 * back, and Done; the tool row below has the three tools, with the options of the tool in use above
 * it. In landscape the tools turn into a column on the trailing edge.
 *
 * Done hands the edited picture on through [onEdited] ([sourceUri] is the photo it replaces); close
 * asks first when there are edits, and the app lock closes the editor with them discarded.
 */
@Composable
fun MediaEditorScreen(
    sourceUri: String,
    onEdited: (sourceUri: String, editedUri: String) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val editor: MediaEditorViewModel = hiltViewModel(key = sourceUri)
    LaunchedEffect(editor, sourceUri) { editor.start(sourceUri) }

    val notifier = LocalInAppNotifier.current
    val currentOnEdited by rememberUpdatedState(onEdited)
    val currentOnClose by rememberUpdatedState(onClose)
    LaunchedEffect(editor) {
        editor.events.collect { event ->
            when (event) {
                is EditorEvent.Saved -> {
                    currentOnEdited(event.sourceUri, event.editedUri)
                    editor.release()
                }
                EditorEvent.Closed -> {
                    currentOnClose()
                    editor.release()
                }
                EditorEvent.SaveFailed -> notifier.show(R.string.attachment_error_prepare, NoticeTone.Error)
            }
        }
    }

    var confirmingDiscard by remember { mutableStateOf(false) }
    val requestClose = {
        if (editor.hasEdits) {
            confirmingDiscard = true
        } else {
            onClose()
            editor.release()
        }
    }
    BackHandler(onBack = requestClose)

    EditorLayout(editor, onClose = requestClose, modifier = modifier)

    if (confirmingDiscard) {
        EditorDiscardModal(
            onDiscard = {
                confirmingDiscard = false
                onClose()
                editor.release()
            },
            onKeepEditing = { confirmingDiscard = false },
        )
    }
}

@Composable
private fun EditorLayout(editor: MediaEditorViewModel, onClose: () -> Unit, modifier: Modifier = Modifier) {
    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .safeDrawingPadding(),
    ) {
        val landscape = maxWidth > maxHeight
        Column(modifier = Modifier.fillMaxSize()) {
            EditorTopBar(editor, onClose = onClose)
            if (landscape) {
                Row(modifier = Modifier.weight(1f)) {
                    EditorCanvas(editor, modifier = Modifier.weight(1f))
                    EditorControls(editor, vertical = true, modifier = Modifier.padding(horizontal = Dimensions.spacingSmall))
                }
            } else {
                EditorCanvas(editor, modifier = Modifier.weight(1f))
                EditorControls(editor, vertical = false, modifier = Modifier.padding(vertical = Dimensions.spacingMedium))
            }
        }
    }
}

// top bar

@Composable
private fun EditorTopBar(editor: MediaEditorViewModel, onClose: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Dimensions.spacingMedium, vertical = Dimensions.spacingSmall),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
    ) {
        GlassTool(
            glyph = NyxIcons.X,
            label = stringResource(R.string.editor_discard_confirm),
            onClick = onClose,
            enabled = !editor.isSaving,
        )
        if (editor.canUndo) {
            GlassTool(
                glyph = NyxIcons.ArrowBackUp,
                label = stringResource(R.string.editor_undo),
                onClick = editor::undo,
            )
        }
        Spacer(modifier = Modifier.weight(1f))
        GlassButton(
            text = stringResource(R.string.editor_done),
            onClick = editor::done,
            size = ButtonSize.Small,
            icon = NyxIcons.Check,
            enabled = editor.phase == EditorPhase.READY && !editor.isSaving,
            fitOneLine = true,
            modifier = Modifier.widthIn(max = DONE_MAX_WIDTH),
        )
    }
}

// picture

@Composable
private fun EditorCanvas(editor: MediaEditorViewModel, modifier: Modifier = Modifier) {
    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val bitmap = editor.bitmap
        when {
            editor.phase == EditorPhase.FAILED -> Text(
                text = stringResource(R.string.attachment_state_unopenable),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = HINT_ALPHA),
            )
            bitmap == null -> CircularProgressIndicator(color = MaterialTheme.colorScheme.onBackground.copy(alpha = HINT_ALPHA))
            else -> EditorPicture(editor, bitmap)
        }
    }
}

@Composable
private fun EditorPicture(editor: MediaEditorViewModel, bitmap: android.graphics.Bitmap) {
    val reach = with(LocalDensity.current) { HANDLE_REACH.toPx() }
    val handleLength = with(LocalDensity.current) { HANDLE_LENGTH.toPx() }
    val lineWidth = with(LocalDensity.current) { LINE_WIDTH.toPx() }
    val handleWidth = with(LocalDensity.current) { HANDLE_WIDTH.toPx() }
    val content = NyxTheme.colors.content
    val scrim = NyxTheme.colors.scrim
    var dragging by remember { mutableStateOf(false) }
    val description = stringResource(R.string.editor_title)

    BoxWithConstraints(modifier = Modifier.fillMaxSize().padding(horizontal = Dimensions.spacingSmall)) {
        val fit = CropMath.fit(bitmap.width, bitmap.height, constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat())
        val currentFit by rememberUpdatedState(fit)

        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .semantics { contentDescription = description }
                .systemGestureExclusion()
                .pointerInput(editor.tool) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val at = currentFit
                        fun toPicture(point: Offset) = Offset((point.x - at.offsetX) / at.scale, (point.y - at.offsetY) / at.scale)
                        if (editor.tool == EditorTool.CROP) {
                            val rect = editor.cropRect ?: return@awaitEachGesture
                            val start = toPicture(down.position)
                            val corner = CropMath.cornerAt(rect, start.x, start.y, reach / at.scale) ?: return@awaitEachGesture
                            down.consume()
                            dragging = true
                            drag(down.id) { change ->
                                val moved = change.positionChange()
                                editor.dragCrop(corner, moved.x / at.scale, moved.y / at.scale)
                                change.consume()
                            }
                            dragging = false
                        } else {
                            down.consume()
                            val start = toPicture(down.position)
                            editor.beginStroke(start.x, start.y)
                            drag(down.id) { change ->
                                val to = toPicture(change.position)
                                editor.continueStroke(to.x, to.y)
                                change.consume()
                            }
                        }
                    }
                },
        ) {
            // Read here so every change to the pixels draws again
            @Suppress("UNUSED_EXPRESSION")
            editor.revision
            val width = (bitmap.width * fit.scale).roundToInt()
            val height = (bitmap.height * fit.scale).roundToInt()
            drawImage(
                image = bitmap.asImageBitmap(),
                dstOffset = IntOffset(fit.offsetX.roundToInt(), fit.offsetY.roundToInt()),
                dstSize = IntSize(width, height),
            )
            val rect = editor.cropRect
            if (editor.tool == EditorTool.CROP && rect != null) {
                val left = fit.offsetX + rect.left * fit.scale
                val top = fit.offsetY + rect.top * fit.scale
                val right = fit.offsetX + rect.right * fit.scale
                val bottom = fit.offsetY + rect.bottom * fit.scale
                val imageRight = fit.offsetX + width
                val imageBottom = fit.offsetY + height
                // What the crop leaves out is dimmed: four bands round the rectangle
                drawRect(scrim, Offset(fit.offsetX, fit.offsetY), Size(width.toFloat(), top - fit.offsetY))
                drawRect(scrim, Offset(fit.offsetX, bottom), Size(width.toFloat(), imageBottom - bottom))
                drawRect(scrim, Offset(fit.offsetX, top), Size(left - fit.offsetX, bottom - top))
                drawRect(scrim, Offset(right, top), Size(imageRight - right, bottom - top))
                drawRect(content.copy(alpha = EDGE_ALPHA), Offset(left, top), Size(right - left, bottom - top), style = Stroke(lineWidth))
                if (dragging) {
                    for (third in 1..2) {
                        val x = left + (right - left) * third / 3f
                        val y = top + (bottom - top) * third / 3f
                        drawLine(content.copy(alpha = GRID_ALPHA), Offset(x, top), Offset(x, bottom), lineWidth)
                        drawLine(content.copy(alpha = GRID_ALPHA), Offset(left, y), Offset(right, y), lineWidth)
                    }
                }
                // Each corner handle is an L along the two edges that meet there
                for ((cx, dx) in listOf(left to 1f, right to -1f)) {
                    for ((cy, dy) in listOf(top to 1f, bottom to -1f)) {
                        drawLine(content, Offset(cx - dx * handleWidth / 2f, cy), Offset(cx + dx * handleLength, cy), handleWidth)
                        drawLine(content, Offset(cx, cy - dy * handleWidth / 2f), Offset(cx, cy + dy * handleLength), handleWidth)
                    }
                }
            }
        }
    }
}

// controls

/** The options of the tool in use, then the row of tools: a row under the picture, a column on the trailing edge in landscape. */
@Composable
private fun EditorControls(editor: MediaEditorViewModel, vertical: Boolean, modifier: Modifier = Modifier) {
    if (vertical) {
        Row(
            modifier = modifier.fillMaxHeight(),
            horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ToolOptions(editor, vertical = true)
            ToolRow(editor, vertical = true)
        }
    } else {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            ToolOptions(editor, vertical = false)
            ToolRow(editor, vertical = false)
        }
    }
}

/** The three tools, spread evenly. */
@Composable
private fun ToolRow(editor: MediaEditorViewModel, vertical: Boolean) {
    val tools: @Composable () -> Unit = {
        ToolButton(editor, EditorTool.CROP, NyxIcons.Crop, stringResource(R.string.editor_crop))
        ToolButton(editor, EditorTool.DRAW, NyxIcons.Brush, stringResource(R.string.editor_draw))
        ToolButton(editor, EditorTool.BLUR, NyxIcons.Droplet, stringResource(R.string.editor_blur))
    }
    if (vertical) {
        Column(
            verticalArrangement = Arrangement.spacedBy(Dimensions.spacingLarge, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) { tools() }
    } else {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceAround,
            verticalAlignment = Alignment.CenterVertically,
        ) { tools() }
    }
}

/** A tool: its glyph alone, the selected one on the faint circle the call controls use for what is on. */
@Composable
private fun ToolButton(editor: MediaEditorViewModel, tool: EditorTool, glyph: NyxGlyph, label: String) {
    PlainTool(glyph, label, selected = editor.tool == tool, onClick = { editor.selectTool(tool) })
}

/** A glyph in a minimum touch target; a [selected] one has a faint circle behind it. */
@Composable
private fun PlainTool(glyph: NyxGlyph, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, selected: Boolean? = null) {
    val content = NyxTheme.colors.content
    Box(
        modifier = modifier
            .size(Dimensions.minTouchTarget)
            .clip(CircleShape)
            .then(if (selected == true) Modifier.background(content.copy(alpha = ON_ALPHA)) else Modifier)
            .clickable(role = if (selected == null) Role.Button else Role.RadioButton, onClick = onClick)
            .semantics {
                contentDescription = label
                selected?.let { this.selected = it }
            },
        contentAlignment = Alignment.Center,
    ) {
        NyxIcon(glyph = glyph, contentDescription = null, tint = content, modifier = Modifier.size(Dimensions.iconSizeMedium))
    }
}

/** A round glass control of the top bar, the size of the camera's. */
@Composable
private fun GlassTool(glyph: NyxGlyph, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    GlassButton(
        text = "",
        onClick = onClick,
        enabled = enabled,
        size = ButtonSize.Small,
        icon = glyph,
        isRound = true,
        contentDescription = label,
        pillColor = Color.Transparent,
        pillContentColor = NyxTheme.colors.content,
        modifier = modifier,
    )
}

@Composable
private fun ToolOptions(editor: MediaEditorViewModel, vertical: Boolean) {
    when (editor.tool) {
        EditorTool.CROP -> Stack(vertical, Dimensions.spacingSmall) {
            PlainTool(NyxIcons.RotateClockwise, stringResource(R.string.editor_rotate), onClick = editor::rotate)
            PlainTool(NyxIcons.Refresh, stringResource(R.string.editor_reset), onClick = editor::resetCrop)
        }
        EditorTool.DRAW -> Stack(!vertical, Dimensions.spacingSmall) {
            Stack(vertical, 0.dp) {
                StrokeWidth.entries.forEach { width -> WidthDot(width, editor.penWidth == width) { editor.selectPenWidth(width) } }
            }
            Stack(vertical, 0.dp) {
                PenColor.entries.forEach { color -> Swatch(color, editor.penColor == color) { editor.selectPenColor(color) } }
            }
        }
        EditorTool.BLUR -> Stack(vertical = true, spacing = Dimensions.spacingSmall) {
            Stack(vertical, 0.dp) {
                StrokeWidth.entries.forEach { width -> WidthDot(width, editor.brushWidth == width) { editor.selectBrushWidth(width) } }
            }
            Text(
                text = stringResource(R.string.editor_blur_hint),
                style = MaterialTheme.typography.labelSmall,
                color = NyxTheme.colors.content.copy(alpha = HINT_ALPHA),
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .widthIn(max = if (vertical) HINT_COLUMN_WIDTH else HINT_ROW_WIDTH)
                    .padding(horizontal = Dimensions.spacingMedium),
            )
        }
    }
}

/** A row, or a column when [vertical], of [content]. */
@Composable
private fun Stack(vertical: Boolean, spacing: Dp, content: @Composable () -> Unit) {
    if (vertical) {
        Column(
            verticalArrangement = Arrangement.spacedBy(spacing),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) { content() }
    } else {
        Row(
            horizontalArrangement = Arrangement.spacedBy(spacing),
            verticalAlignment = Alignment.CenterVertically,
        ) { content() }
    }
}

/** One of the three widths, as a dot of that size; the chosen one has a faint circle behind it. */
@Composable
private fun WidthDot(width: StrokeWidth, selected: Boolean, onClick: () -> Unit) {
    val content = NyxTheme.colors.content
    val label = stringResource(width.labelRes)
    val dot = when (width) {
        StrokeWidth.THIN -> 6.dp
        StrokeWidth.MEDIUM -> 12.dp
        StrokeWidth.THICK -> 20.dp
    }
    Box(
        modifier = Modifier
            .size(Dimensions.minTouchTarget)
            .clip(CircleShape)
            .then(if (selected) Modifier.background(content.copy(alpha = ON_ALPHA)) else Modifier)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .semantics {
                contentDescription = label
                this.selected = selected
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(modifier = Modifier.size(dot).background(content, CircleShape))
    }
}

/** One of the pen's five colours. They are the picture's own colours, so they ignore the theme. */
@Composable
private fun Swatch(color: PenColor, selected: Boolean, onClick: () -> Unit) {
    val content = NyxTheme.colors.content
    val label = stringResource(color.labelRes)
    Box(
        modifier = Modifier
            .size(Dimensions.minTouchTarget)
            .clip(CircleShape)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .semantics {
                contentDescription = label
                this.selected = selected
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(SWATCH)
                .background(Color(color.argb), CircleShape)
                .border(if (selected) 2.dp else 1.dp, content.copy(alpha = if (selected) 1f else RIM_ALPHA), CircleShape),
        )
    }
}

private val SWATCH = 24.dp
private val DONE_MAX_WIDTH = 160.dp
private val HINT_COLUMN_WIDTH = 140.dp
private val HINT_ROW_WIDTH = 320.dp
private val HANDLE_REACH = 40.dp
private val HANDLE_LENGTH = 20.dp
private val HANDLE_WIDTH = 3.dp
private val LINE_WIDTH = 1.dp
private const val ON_ALPHA = 0.2f
private const val HINT_ALPHA = 0.7f
private const val EDGE_ALPHA = 0.8f
private const val GRID_ALPHA = 0.4f
private const val RIM_ALPHA = 0.4f
