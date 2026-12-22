package com.nyx.nyxchat.ui.chat

import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * The control behind the voice bubble and the video viewer (`docs/protocols/attachments.md`, "On the device"): one player
 * at a time, opened and prepared on the first tap, paused and resumed on the next, its position
 * published while it plays, closed when the screen leaves. The app lock releases the player
 * under it and tells no listener, so the control reads the player as it ticks and reflects
 * a player gone idle as gone.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AttachmentPlaybackControllerTest {

    private val published = mutableListOf<PlaybackUi?>()
    private var failures = 0
    private val closed = mutableListOf<Player>()
    private val ended = mutableListOf<String>()

    @Test
    fun `should open, prepare and play on the first tap`() = runTest {
        val player = player()
        val controller = controller { player }

        controller.toggle(ITEM, AttachmentKind.VOICE, 7_400)

        inOrder(player) {
            verify(player).addListener(any())
            verify(player).prepare()
            verify(player).play()
        }
        assertSame(player, controller.player)
        assertEquals(PlaybackUi(ITEM, isPlaying = false, positionMs = 0, durationMs = 7_400), published.last())
    }

    @Test
    fun `should pause the item that is playing on the next tap`() = runTest {
        val player = player()
        val controller = controller { player }
        controller.toggle(ITEM, AttachmentKind.VOICE, 7_400)
        whenever(player.playbackState).thenReturn(Player.STATE_READY)
        whenever(player.isPlaying).thenReturn(true)

        controller.toggle(ITEM, AttachmentKind.VOICE, 7_400)

        verify(player).pause()
        verify(player, never()).release()
        assertSame("the player stays open", player, controller.player)
    }

    @Test
    fun `should resume a paused item on the next tap and restart one that ended`() = runTest {
        val player = player()
        val controller = controller { player }
        controller.toggle(ITEM, AttachmentKind.VOICE, 7_400)
        whenever(player.playbackState).thenReturn(Player.STATE_READY)
        whenever(player.isPlaying).thenReturn(false)

        controller.toggle(ITEM, AttachmentKind.VOICE, 7_400)
        verify(player, never()).seekTo(0L)

        whenever(player.playbackState).thenReturn(Player.STATE_ENDED)
        controller.toggle(ITEM, AttachmentKind.VOICE, 7_400)

        verify(player).seekTo(0L)
        verify(player, org.mockito.kotlin.times(3)).play()
    }

    @Test
    fun `should close the playing item when another one is tapped`() = runTest {
        val first = player()
        val second = player()
        val players = ArrayDeque(listOf(first, second))
        val controller = controller { players.removeFirst() }
        controller.toggle(ITEM, AttachmentKind.VOICE, 7_400)

        controller.toggle(OTHER_ITEM, AttachmentKind.VOICE, 3_000)

        assertEquals(listOf(first), closed)
        verify(first).removeListener(any())
        assertSame(second, controller.player)
        assertEquals(OTHER_ITEM, published.last()?.attachmentId)
    }

    @Test
    fun `should publish the position while the player plays and once more when it stops`() = runTest {
        val player = player()
        val controller = controller(interval = 100L) { player }
        controller.toggle(ITEM, AttachmentKind.VOICE, 7_400)
        val listener = listenerOf(player)
        whenever(player.playbackState).thenReturn(Player.STATE_READY)
        whenever(player.isPlaying).thenReturn(true)
        whenever(player.currentPosition).thenReturn(1_000L)

        listener.onIsPlayingChanged(true)
        runCurrent()
        assertEquals(PlaybackUi(ITEM, isPlaying = true, positionMs = 1_000, durationMs = 7_400), published.last())

        whenever(player.currentPosition).thenReturn(1_100L)
        advanceTimeBy(100L)
        runCurrent()
        assertEquals(1_100L, published.last()?.positionMs)

        // The player stops on its own (the end, or a pause from outside): one last publish, then quiet
        whenever(player.isPlaying).thenReturn(false)
        advanceTimeBy(100L)
        runCurrent()
        assertFalse(published.last()!!.isPlaying)
        val count = published.size
        advanceTimeBy(500L)
        runCurrent()
        assertEquals("the loop ended", count, published.size)
    }

    @Test
    fun `should treat a player the lock released as gone and open a fresh one on the next tap`() = runTest {
        val first = player()
        val second = player()
        val players = ArrayDeque(listOf(first, second))
        val controller = controller(interval = 100L) { players.removeFirst() }
        controller.toggle(ITEM, AttachmentKind.VOICE, 7_400)
        val listener = listenerOf(first)
        whenever(first.playbackState).thenReturn(Player.STATE_READY)
        whenever(first.isPlaying).thenReturn(true)
        listener.onIsPlayingChanged(true)
        runCurrent()

        // The lock releases it: the state is idle again, and nothing was told
        whenever(first.playbackState).thenReturn(Player.STATE_IDLE)
        whenever(first.isPlaying).thenReturn(false)
        advanceTimeBy(100L)
        runCurrent()

        assertNull("the control shows nothing playing", published.last())
        assertNull(controller.player)
        assertEquals("closing it again is left to the registry, which knows it is gone", listOf(first), closed)

        controller.toggle(ITEM, AttachmentKind.VOICE, 7_400)

        assertSame(second, controller.player)
        verify(second).prepare()
    }

    @Test
    fun `should take the player's own duration once it is ready`() = runTest {
        val player = player()
        val controller = controller { player }
        controller.toggle(ITEM, AttachmentKind.VOICE, 7_400)
        whenever(player.duration).thenReturn(7_912L)

        listenerOf(player).onPlaybackStateChanged(Player.STATE_READY)

        assertEquals(7_912L, published.last()?.durationMs)
    }

    @Test
    fun `should pause at the start when the player ends`() = runTest {
        val player = player()
        val controller = controller { player }
        controller.toggle(ITEM, AttachmentKind.VOICE, 7_400)

        listenerOf(player).onPlaybackStateChanged(Player.STATE_ENDED)

        verify(player).pause()
        verify(player).seekTo(0L)
    }

    @Test
    fun `should say which item played to its end, once it is back at the start`() = runTest {
        val player = player()
        val controller = controller { player }
        controller.toggle(ITEM, AttachmentKind.VOICE, 7_400)

        listenerOf(player).onPlaybackStateChanged(Player.STATE_ENDED)

        assertEquals(listOf(ITEM), ended)
        assertEquals(0L, published.last()?.positionMs)
    }

    @Test
    fun `should open the next item from the end of the first, at the speed it was left at`() = runTest {
        val first = player()
        val second = player()
        val players = ArrayDeque(listOf(first, second))
        lateinit var controller: AttachmentPlaybackController
        controller = controller(onEnded = { controller.toggle(OTHER_ITEM, AttachmentKind.VOICE, 3_000) }) { players.removeFirst() }
        controller.toggle(ITEM, AttachmentKind.VOICE, 7_400)
        controller.cycleSpeed()

        listenerOf(first).onPlaybackStateChanged(Player.STATE_ENDED)

        assertSame(second, controller.player)
        verify(second).setPlaybackSpeed(1.5f)
        assertEquals(listOf(first), closed)
    }

    @Test
    fun `should close the player and say so once when it fails`() = runTest {
        val player = player()
        val controller = controller { player }
        controller.toggle(ITEM, AttachmentKind.VOICE, 7_400)

        listenerOf(player).onPlayerError(PlaybackException("damaged", null, PlaybackException.ERROR_CODE_IO_UNSPECIFIED))

        assertEquals(listOf(player), closed)
        assertEquals(1, failures)
        assertNull(published.last())
    }

    @Test
    fun `should say so once and hold nothing when the player cannot be opened`() = runTest {
        val controller = controller { throw IllegalStateException("no row") }

        controller.toggle(ITEM, AttachmentKind.VOICE, 7_400)

        assertEquals(1, failures)
        assertNull(controller.player)
        assertTrue(published.isEmpty())
    }

    @Test
    fun `should close the open player when the screen leaves`() = runTest {
        val player = player()
        val controller = controller { player }
        controller.toggle(ITEM, AttachmentKind.VOICE, 7_400)

        controller.stop()

        assertEquals(listOf(player), closed)
        assertNull(controller.player)
        assertNull(published.last())
    }

    @Test
    fun `should cycle the speed 1, 1_5, 2 and back, on the open player each time`() = runTest {
        val player = player()
        val controller = controller { player }
        controller.toggle(ITEM, AttachmentKind.VOICE, 7_400)
        assertEquals(1f, published.last()?.speed)

        val seen = List(3) {
            controller.cycleSpeed()
            published.last()!!.speed
        }

        assertEquals(listOf(1.5f, 2f, 1f), seen)
        inOrder(player) {
            verify(player).setPlaybackSpeed(1f)
            verify(player).setPlaybackSpeed(1.5f)
            verify(player).setPlaybackSpeed(2f)
            verify(player).setPlaybackSpeed(1f)
        }
    }

    @Test
    fun `should open the next note at the speed the last one was left at`() = runTest {
        val first = player()
        val second = player()
        val players = ArrayDeque(listOf(first, second))
        val controller = controller { players.removeFirst() }
        controller.toggle(ITEM, AttachmentKind.VOICE, 7_400)
        controller.cycleSpeed()
        controller.cycleSpeed()

        controller.toggle(OTHER_ITEM, AttachmentKind.VOICE, 3_000)

        verify(second).setPlaybackSpeed(2f)
        assertEquals(2f, published.last()?.speed)
    }

    @Test
    fun `should move the open note by the player's length and leave it paused or playing as it was`() = runTest {
        val player = player()
        val controller = controller { player }
        controller.toggle(ITEM, AttachmentKind.VOICE, 7_400)
        whenever(player.playbackState).thenReturn(Player.STATE_READY)
        whenever(player.isPlaying).thenReturn(false)
        // The sender claimed 7.4 s; the file is shorter
        whenever(player.duration).thenReturn(5_000L)

        controller.seekTo(ITEM, AttachmentKind.VOICE, 7_400, 0.5f)

        verify(player).seekTo(2_500L)
        verify(player, org.mockito.kotlin.times(1)).play()
        whenever(player.currentPosition).thenReturn(2_500L)
        controller.seekTo(ITEM, AttachmentKind.VOICE, 7_400, 0.5f)
        assertEquals(2_500L, published.last()?.positionMs)
        assertFalse(published.last()!!.isPlaying)
    }

    @Test
    fun `should hold a seek on a player that is not ready and apply it on the first ready`() = runTest {
        val player = player()
        val controller = controller { player }
        controller.toggle(ITEM, AttachmentKind.VOICE, 7_400)

        controller.seekTo(ITEM, AttachmentKind.VOICE, 7_400, 0.5f)
        verify(player, never()).seekTo(any<Long>())

        whenever(player.duration).thenReturn(5_000L)
        listenerOf(player).onPlaybackStateChanged(Player.STATE_READY)

        verify(player).seekTo(2_500L)
    }

    @Test
    fun `should do nothing to an open note whose length nobody knows`() = runTest {
        val player = player()
        val controller = controller { player }
        controller.toggle(ITEM, AttachmentKind.VOICE, 0)
        whenever(player.playbackState).thenReturn(Player.STATE_READY)

        controller.seekTo(ITEM, AttachmentKind.VOICE, 0, 0.5f)

        verify(player, never()).seekTo(any<Long>())
    }

    @Test
    fun `should open a note that is not the current one and play it from the fraction once ready`() = runTest {
        val first = player()
        val second = player()
        val players = ArrayDeque(listOf(first, second))
        val controller = controller { players.removeFirst() }
        controller.toggle(ITEM, AttachmentKind.VOICE, 7_400)

        controller.seekTo(OTHER_ITEM, AttachmentKind.VOICE, 3_000, 0.5f)

        assertEquals(listOf(first), closed)
        inOrder(second) {
            verify(second).setPlaybackSpeed(1f)
            verify(second).prepare()
            verify(second).play()
        }
        whenever(second.duration).thenReturn(3_000L)
        listenerOf(second).onPlaybackStateChanged(Player.STATE_READY)
        verify(second).seekTo(1_500L)
        assertEquals(OTHER_ITEM, published.last()?.attachmentId)
    }

    @Test
    fun `should open a note whose length is unknown and still reach the fraction`() = runTest {
        val player = player()
        val controller = controller { player }

        controller.seekTo(ITEM, AttachmentKind.VOICE, null, 0.5f)

        whenever(player.duration).thenReturn(4_000L)
        listenerOf(player).onPlaybackStateChanged(Player.STATE_READY)
        verify(player).seekTo(2_000L)
    }

    @Test
    fun `should reopen a note whose player was released and go to the fraction`() = runTest {
        val first = player()
        val second = player()
        val players = ArrayDeque(listOf(first, second))
        val controller = controller { players.removeFirst() }
        controller.toggle(ITEM, AttachmentKind.VOICE, 7_400)
        whenever(first.playbackState).thenReturn(Player.STATE_IDLE)

        controller.seekTo(ITEM, AttachmentKind.VOICE, 7_400, 0.5f)

        assertSame(second, controller.player)
        whenever(second.duration).thenReturn(7_400L)
        listenerOf(second).onPlaybackStateChanged(Player.STATE_READY)
        verify(second).seekTo(3_700L)
    }

    @Test
    fun `should apply the speed before preparing`() = runTest {
        val player = player()
        val controller = controller { player }

        controller.toggle(ITEM, AttachmentKind.VOICE, 7_400)

        inOrder(player) {
            verify(player).setPlaybackSpeed(1f)
            verify(player).prepare()
        }
    }

    @Test
    fun `should clamp a seek to the ends of the note, short of the very end`() = runTest {
        val player = player()
        val controller = controller { player }
        controller.toggle(ITEM, AttachmentKind.VOICE, 7_400)
        whenever(player.playbackState).thenReturn(Player.STATE_READY)
        whenever(player.duration).thenReturn(7_400L)

        controller.seekTo(ITEM, AttachmentKind.VOICE, 7_400, 1.7f)
        controller.seekTo(ITEM, AttachmentKind.VOICE, 7_400, -0.3f)

        verify(player).seekTo(7_399L)
        verify(player).seekTo(0L)
    }

    @Test
    fun `should start the first note at the speed stored from an earlier session`() = runTest {
        val player = player()
        val controller = controller(storedSpeed = 2f) { player }

        controller.toggle(ITEM, AttachmentKind.VOICE, 7_400)

        verify(player).setPlaybackSpeed(2f)
        assertEquals(2f, published.last()?.speed)
    }

    @Test
    fun `should fall back to 1x for a stored speed it has no step for`() = runTest {
        val player = player()
        val controller = controller(storedSpeed = 0f) { player }

        controller.toggle(ITEM, AttachmentKind.VOICE, 7_400)

        verify(player).setPlaybackSpeed(1f)
    }

    @Test
    fun `should report each chosen speed to be stored`() = runTest {
        val chosen = mutableListOf<Float>()
        val controller = controller(onSpeedChosen = { chosen += it }) { player() }

        controller.cycleSpeed()
        controller.cycleSpeed()
        controller.cycleSpeed()

        assertEquals(listOf(1.5f, 2f, 1f), chosen)
    }

    @Test
    fun `should close only the item it is asked about`() = runTest {
        val player = player()
        val controller = controller { player }
        controller.toggle(ITEM, AttachmentKind.VOICE, 7_400)

        controller.stopIfOpen("another-item")
        assertTrue(closed.isEmpty())

        controller.stopIfOpen(ITEM)
        assertEquals(listOf(player), closed)
        assertNull(published.last())
    }

    private fun kotlinx.coroutines.test.TestScope.controller(
        interval: Long = 250L,
        storedSpeed: Float? = null,
        onSpeedChosen: (Float) -> Unit = {},
        onEnded: (String) -> Unit = { ended += it },
        open: (String) -> Player,
    ) = AttachmentPlaybackController(
        scope = this,
        openPlayer = { id, _ -> open(id) },
        closePlayer = { closed += it },
        onPlayback = { published += it },
        onFailure = { failures++ },
        progressIntervalMs = interval,
        storedSpeed = storedSpeed,
        onSpeedChosen = onSpeedChosen,
        onEnded = onEnded,
    )

    private fun player(): Player = mock<Player>().also { player ->
        whenever(player.playbackState).thenReturn(Player.STATE_BUFFERING)
        whenever(player.currentPosition).thenReturn(0L)
    }

    private fun listenerOf(player: Player): Player.Listener {
        val captor = argumentCaptor<Player.Listener>()
        verify(player).addListener(captor.capture())
        return captor.firstValue
    }

    private companion object {
        const val ITEM = "item-1"
        const val OTHER_ITEM = "item-2"
    }
}
