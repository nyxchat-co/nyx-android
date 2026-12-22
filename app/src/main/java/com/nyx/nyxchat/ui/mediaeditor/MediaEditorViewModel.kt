package com.nyx.nyxchat.ui.mediaeditor

import android.graphics.Bitmap
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.attachment.editor.PhotoEdits
import com.nyx.nyxchat.domain.attachment.usecase.DiscardCapturedPhotoUseCase
import com.nyx.nyxchat.domain.attachment.usecase.EditedPhotoParams
import com.nyx.nyxchat.domain.attachment.usecase.ObservePhotoEditLocksUseCase
import com.nyx.nyxchat.domain.attachment.usecase.OpenPhotoForEditUseCase
import com.nyx.nyxchat.domain.attachment.usecase.SaveEditedPhotoUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import kotlin.math.max

internal enum class EditorTool { CROP, DRAW, BLUR }

internal enum class EditorPhase { LOADING, READY, FAILED }

/** The three widths of the pen and of the blur brush, as parts of the picture's long edge. */
internal enum class StrokeWidth(val penFraction: Float, val brushFraction: Float, @StringRes val labelRes: Int) {
    THIN(0.004f, 0.06f, R.string.editor_width_thin),
    MEDIUM(0.009f, 0.10f, R.string.editor_width_medium),
    THICK(0.018f, 0.16f, R.string.editor_width_thick),
}

/** The pen's five colours: the picture's own, not the app's theme. */
internal enum class PenColor(val argb: Int, @StringRes val labelRes: Int) {
    WHITE(0xFFFFFFFF.toInt(), R.string.editor_color_white),
    BLACK(0xFF000000.toInt(), R.string.editor_color_black),
    YELLOW(0xFFFFD60A.toInt(), R.string.editor_color_yellow),
    RED(0xFFFF453A.toInt(), R.string.editor_color_red),
    BLUE(0xFF0A84FF.toInt(), R.string.editor_color_blue),
}

internal sealed interface EditorEvent {
    /** The edit was kept as [editedUri] in place of [sourceUri]. */
    class Saved(val sourceUri: String, val editedUri: String) : EditorEvent

    /** The editor ends with the original untouched: Done with no edit, or the app lock. */
    data object Closed : EditorEvent

    /** The edit could not be written; the editor stays open. */
    data object SaveFailed : EditorEvent
}

/**
 * The media editor's working copy of one pending photo (`docs/protocols/attachments.md`). The copy lives here
 * so a turn of the phone keeps the edits; it is a bitmap the edits change in place (pen strokes
 * and the blur brush, [PhotoEdits]) or replace (crop and rotate), so nothing is a layer over it.
 * Undo steps are earlier bitmaps held in memory only, up to [MAX_UNDO]; they go with the editor,
 * as does everything when the app lock closes it. Nothing here logs.
 */
@HiltViewModel
internal class MediaEditorViewModel @Inject constructor(
    private val openPhoto: OpenPhotoForEditUseCase,
    private val saveEdited: SaveEditedPhotoUseCase,
    private val discardCaptured: DiscardCapturedPhotoUseCase,
    observeLocks: ObservePhotoEditLocksUseCase,
) : ViewModel() {

    var phase by mutableStateOf(EditorPhase.LOADING)
        private set

    /** The working copy; null until it is decoded and after the editor is released. */
    var bitmap by mutableStateOf<Bitmap?>(null)
        private set

    /** Counts each change to the working copy's pixels, so a draw that shows them runs again. */
    var revision by mutableIntStateOf(0)
        private set

    var cropRect by mutableStateOf<CropRect?>(null)
        private set

    var tool by mutableStateOf(EditorTool.CROP)
        private set

    var penWidth by mutableStateOf(StrokeWidth.MEDIUM)
        private set

    var penColor by mutableStateOf(PenColor.WHITE)
        private set

    var brushWidth by mutableStateOf(StrokeWidth.MEDIUM)
        private set

    var canUndo by mutableStateOf(false)
        private set

    var isSaving by mutableStateOf(false)
        private set

    private val history = ArrayDeque<Bitmap>()
    private var sourceUri: String? = null

    /** Set once the oldest undo step is dropped: from then on the picture differs from the original whatever undo does. */
    private var lostOriginal = false

    /** Counts the photos this editor has been released from, so a late result knows its photo is gone. */
    private var session = 0
    private var lastX = 0f
    private var lastY = 0f

    private val _events = Channel<EditorEvent>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    /** Whether anything was changed, so leaving asks first. */
    val hasEdits: Boolean
        get() = history.isNotEmpty() || lostOriginal || isCropped

    private val isCropped: Boolean
        get() {
            val current = bitmap ?: return false
            val rect = cropRect ?: return false
            return rect != CropMath.full(current.width, current.height)
        }

    init {
        viewModelScope.launch {
            observeLocks().collect {
                release()
                _events.send(EditorEvent.Closed)
            }
        }
    }

    /** Opens [uri] for editing, once; the same call again, as after a turn, changes nothing. */
    fun start(uri: String) {
        if (sourceUri == uri) return
        sourceUri = uri
        phase = EditorPhase.LOADING
        viewModelScope.launch {
            val opened = openPhoto(uri)
            if (sourceUri != uri) {
                opened?.recycle()
                return@launch
            }
            if (opened == null) {
                phase = EditorPhase.FAILED
            } else {
                bitmap = opened
                cropRect = CropMath.full(opened.width, opened.height)
                phase = EditorPhase.READY
            }
        }
    }

    fun selectTool(next: EditorTool) {
        if (next == tool) return
        if (tool == EditorTool.CROP) commitCrop()
        tool = next
    }

    fun selectPenWidth(width: StrokeWidth) {
        penWidth = width
    }

    fun selectPenColor(color: PenColor) {
        penColor = color
    }

    fun selectBrushWidth(width: StrokeWidth) {
        brushWidth = width
    }

    // crop and rotate

    fun dragCrop(corner: CropCorner, dx: Float, dy: Float) {
        val current = bitmap ?: return
        val rect = cropRect ?: return
        cropRect = CropMath.drag(rect, corner, dx, dy, current.width, current.height, MIN_CROP_SIDE)
    }

    fun resetCrop() {
        val current = bitmap ?: return
        cropRect = CropMath.full(current.width, current.height)
    }

    fun rotate() {
        val current = bitmap ?: return
        val rect = cropRect ?: return
        val turned = PhotoEdits.rotateClockwise(current)
        keepStep(current)
        bitmap = turned
        cropRect = CropMath.rotateClockwise(rect, current.height)
        revision++
    }

    /** Cuts the picture to the crop rectangle, when it is not the whole picture. */
    private fun commitCrop() {
        val current = bitmap ?: return
        val rect = cropRect ?: return
        if (!isCropped) return
        val (x, y, width, height) = CropMath.toPixels(rect, current.width, current.height)
        val cut = PhotoEdits.crop(current, x, y, width, height)
        keepStep(current)
        bitmap = cut
        cropRect = CropMath.full(cut.width, cut.height)
        revision++
    }

    // pen and blur

    /** A finger went down at ([x], [y]) in picture pixels: the stroke starts there. */
    fun beginStroke(x: Float, y: Float) {
        val current = bitmap ?: return
        if (tool == EditorTool.CROP) return
        keepStep(PhotoEdits.copyOf(current))
        lastX = x
        lastY = y
        paint(current, x, y)
    }

    fun continueStroke(x: Float, y: Float) {
        val current = bitmap ?: return
        if (tool == EditorTool.CROP) return
        paint(current, x, y)
    }

    private fun paint(current: Bitmap, x: Float, y: Float) {
        val longEdge = max(current.width, current.height)
        when (tool) {
            EditorTool.DRAW -> PhotoEdits.stroke(current, lastX, lastY, x, y, longEdge * penWidth.penFraction, penColor.argb)
            EditorTool.BLUR -> PhotoEdits.blur(current, lastX, lastY, x, y, longEdge * brushWidth.brushFraction)
            EditorTool.CROP -> return
        }
        lastX = x
        lastY = y
        revision++
    }

    // undo, done, close

    fun undo() {
        val previous = history.removeLastOrNull() ?: return
        bitmap?.recycle()
        bitmap = previous
        cropRect = CropMath.full(previous.width, previous.height)
        canUndo = history.isNotEmpty()
        revision++
    }

    /** Done: the edited picture takes the original's place; with no edit, the editor just closes. */
    fun done() {
        if (isSaving) return
        commitCrop()
        val uri = sourceUri
        val edited = bitmap
        if (uri == null || edited == null || !hasEdits) {
            viewModelScope.launch { _events.send(EditorEvent.Closed) }
            return
        }
        isSaving = true
        val saving = session
        viewModelScope.launch {
            val savedUri = saveEdited(EditedPhotoParams(edited))
            if (saving != session) {
                // The app lock came first: nothing of the edit may outlive it
                savedUri?.let(discardCaptured::invoke)
                return@launch
            }
            isSaving = false
            _events.send(if (savedUri == null) EditorEvent.SaveFailed else EditorEvent.Saved(uri, savedUri))
        }
    }

    /** Drops the working copy and every undo step, so the next photo starts clean. */
    fun release() {
        session++
        // A save in flight still reads its bitmap; the garbage collector takes it then
        if (!isSaving) {
            history.forEach { it.recycle() }
            bitmap?.recycle()
        }
        history.clear()
        lostOriginal = false
        bitmap = null
        cropRect = null
        sourceUri = null
        tool = EditorTool.CROP
        canUndo = false
        isSaving = false
        phase = EditorPhase.LOADING
    }

    override fun onCleared() {
        release()
    }

    /** Keeps [step] as what undo returns to, dropping the oldest beyond [MAX_UNDO]. */
    private fun keepStep(step: Bitmap) {
        history.addLast(step)
        if (history.size > MAX_UNDO) {
            history.removeFirst().recycle()
            // The step that was the unedited photo is gone, so undo can no longer say it is back
            lostOriginal = true
        }
        canUndo = true
    }

    companion object {
        /** How many steps undo goes back: each holds a whole working copy. */
        const val MAX_UNDO = 5

        /** The smallest side the crop rectangle keeps, in picture pixels. */
        const val MIN_CROP_SIDE = 48f
    }
}
