package com.nyx.nyxchat.data.attachments.view

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.os.SystemClock
import androidx.core.graphics.createBitmap
import com.nyx.nyxchat.data.attachments.media.AnimationFrame
import com.nyx.nyxchat.data.attachments.media.FrameBlend
import com.nyx.nyxchat.data.attachments.media.FrameDispose
import com.nyx.nyxchat.data.attachments.media.SplitAnimation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async

/**
 * The canvas of an animation in this process: the frames the isolated decoder returned are drawn
 * onto it in order, each after the disposal of the one before (`docs/protocols/attachments.md`, "On the device").
 *
 * A frame is drawn over the canvas ([FrameBlend.OVER]) or replaces its rectangle
 * ([FrameBlend.SOURCE]); a disposal clears the rectangle to transparent or restores what it held
 * before the frame. [bitmap] is what shows.
 */
internal class FrameCompositor(val width: Int, val height: Int) {
    val bitmap: Bitmap = createBitmap(width, height, Bitmap.Config.ARGB_8888)
    private val canvas = Canvas(bitmap)
    private val replace = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC) }
    private val over = Paint()
    private val clear = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }

    private var applied: AnimationFrame? = null
    private var before: Bitmap? = null

    /** Disposes of the frame drawn last, then draws [pixels] as [frame]. */
    fun apply(frame: AnimationFrame, pixels: Bitmap) {
        disposeApplied()
        if (frame.dispose == FrameDispose.PREVIOUS) before = Bitmap.createBitmap(bitmap, frame.x, frame.y, frame.width, frame.height)
        canvas.drawBitmap(pixels, frame.x.toFloat(), frame.y.toFloat(), if (frame.blend == FrameBlend.SOURCE) replace else over)
        applied = frame
    }

    /** Starts a loop over: nothing of the last one stays. */
    fun reset() {
        disposeApplied()
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), clear)
    }

    private fun disposeApplied() {
        val frame = applied ?: return
        when (frame.dispose) {
            FrameDispose.KEEP -> Unit
            FrameDispose.BACKGROUND -> canvas.drawRect(Rect(frame.x, frame.y, frame.x + frame.width, frame.y + frame.height), clear)
            FrameDispose.PREVIOUS -> before?.let { canvas.drawBitmap(it, frame.x.toFloat(), frame.y.toFloat(), replace) }
        }
        before?.recycle()
        before = null
        applied = null
    }
}

/**
 * An animation that plays frame by frame, decoding each frame in the isolated process
 * (`docs/protocols/attachments.md`, "On the device"). No codec runs on a peer's bytes here: [decode] returns the pixels of one
 * frame, and this drawable only composites them ([FrameCompositor]) and keeps the time.
 *
 * - **Ahead.** While one frame shows, the next [AHEAD] are being decoded. The isolated decoder
 *   takes one image at a time, so several animations take turns.
 * - **Late or failed.** A frame that is not decoded when its time comes holds the current one until
 *   it is, and the delays then run from that moment. A frame that failed is skipped: the canvas
 *   keeps the last good frame, and the loop goes on with the next.
 * - **Loops.** [SplitAnimation.plays] plays, or for ever; after the last the final frame stays.
 * - **Stop.** [stop] keeps the frame it is on and [start] goes on from it. A decode that was already
 *   asked for finishes and is dropped; nothing is cancelled, because ending a decode in flight
 *   ends the decoder's process.
 * - **The session.** Once [usable] is false the animation stops for good and its stills are zeroed.
 *
 * [firstFrame] is the decoded first frame, whose bitmap this takes over. Every call is on the
 * main thread, as the view system's are; [decode] runs on [dispatcher].
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class FrameAnimationDrawable(
    private val animation: SplitAnimation,
    firstFrame: Bitmap,
    private val decode: suspend (AnimationFrame) -> Bitmap?,
    dispatcher: CoroutineDispatcher,
    private val usable: () -> Boolean = { true },
    private val now: () -> Long = SystemClock::uptimeMillis,
) : Drawable(),
    Animatable {

    private val compositor = FrameCompositor(animation.width, animation.height)
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val frames = animation.frames

    /** The frames being decoded, in the order they will show. */
    private val ahead = ArrayDeque<Pair<Int, Deferred<Bitmap?>>>()

    private var shown = 0
    private var plays = 0
    private var running = false
    private var finished = false

    /** Whether a decode is awaited that the next advance needs. */
    private var waiting = false

    /** When the frame on show ends. */
    private var due = 0L

    private val advanceTask = Runnable { advance() }

    /** Frames that failed one after the other. */
    private var failed = 0

    init {
        compositor.apply(frames[0], firstFrame)
        firstFrame.recycle()
    }

    override fun start() {
        if (running || finished || frames.size < 2 || !usable()) return
        running = true
        due = now() + frames[shown].delayMillis
        refill()
        schedule(due)
    }

    override fun stop() {
        if (!running) return
        running = false
        waiting = false
        unscheduleSelf(advanceTask)
        ahead.clear()
    }

    override fun isRunning(): Boolean = running

    private fun advance() {
        if (!running) return
        if (!usable()) {
            end()
            animation.wipe()
            return
        }
        // A wake-up left over from before a stop comes early
        if (!waiting && now() < due) {
            schedule(due)
            return
        }
        refill()
        val head = ahead.firstOrNull()
        if (head == null) {
            end()
            return
        }
        val (next, pending) = head
        if (!pending.isCompleted) {
            if (!waiting) {
                waiting = true
                pending.invokeOnCompletion { schedule(now()) }
            }
            return
        }
        waiting = false
        ahead.removeFirst()
        val pixels = try {
            pending.getCompleted()
        } catch (e: Exception) {
            null
        }
        if (next == 0) {
            compositor.reset()
            plays++
        }
        if (pixels != null) {
            failed = 0
            compositor.apply(frames[next], pixels)
            pixels.recycle()
            invalidateSelf()
        } else if (++failed >= MAX_FAILED) {
            // A peer's file that the decoder keeps refusing stops on its last good frame
            end()
            return
        }
        shown = next
        val time = now()
        if (time - due > LATE_MS) due = time
        due += frames[shown].delayMillis
        refill()
        schedule(due)
    }

    private fun schedule(at: Long) {
        unscheduleSelf(advanceTask)
        scheduleSelf(advanceTask, at)
    }

    private fun end() {
        running = false
        finished = true
        ahead.clear()
    }

    /** Asks for the frames that show after the one on show, up to [AHEAD] of them, that are not asked for yet. */
    private fun refill() {
        val wanted = upcoming()
        while (ahead.size < wanted.size) {
            val index = wanted[ahead.size]
            ahead.addLast(index to scope.async { decodeOrNull(frames[index]) })
        }
    }

    /** The indices of the frames that follow the one on show: fewer when the last play ends first. */
    private fun upcoming(): List<Int> {
        val indices = ArrayList<Int>(AHEAD)
        var at = shown
        var done = plays
        repeat(AHEAD) {
            at = when {
                at + 1 < frames.size -> at + 1
                animation.plays == 0 || done + 1 < animation.plays -> {
                    done++
                    0
                }
                else -> return indices
            }
            indices += at
        }
        return indices
    }

    private suspend fun decodeOrNull(frame: AnimationFrame): Bitmap? = try {
        decode(frame)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    override fun draw(canvas: Canvas) {
        canvas.drawBitmap(compositor.bitmap, null, bounds, paint)
    }

    override fun getIntrinsicWidth(): Int = animation.width

    override fun getIntrinsicHeight(): Int = animation.height

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java", ReplaceWith("PixelFormat.TRANSLUCENT"))
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    private companion object {
        const val AHEAD = 2

        /** Frames that fail one after the other before the animation gives up. */
        const val MAX_FAILED = 8

        /** A frame that comes this late starts the delays over from now, instead of making up the time. */
        const val LATE_MS = 50L
    }
}
