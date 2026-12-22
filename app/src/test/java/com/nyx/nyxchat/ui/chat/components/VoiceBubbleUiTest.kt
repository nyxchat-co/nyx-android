package com.nyx.nyxchat.ui.chat.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import com.nyx.nyxchat.domain.attachment.model.TransferState
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.chat.AttachmentAction
import com.nyx.nyxchat.ui.chat.AttachmentUi
import com.nyx.nyxchat.ui.chat.MediaSummary
import com.nyx.nyxchat.ui.chat.PlaybackUi
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The voice bubble's speed chip and seekable track (`docs/protocols/attachments.md`, "On the device"): the chip appears once
 * the note is open and names the speed it is at; the track reads as a slider a screen reader can
 * set; the time follows the media, not the speed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class VoiceBubbleUiTest {

    @Test
    fun `should show no speed chip until the note is open`() {
        ComposeSemanticsHost {
            MyApplicationTheme { bubble(playback = null) }
        }.use { host ->
            assertFalse(host.hasText("1×"))
            assertTrue(host.hasText("0:07"))
        }
    }

    @Test
    fun `should label the chip with the speed and the time in media time`() {
        ComposeSemanticsHost {
            MyApplicationTheme { bubble(playback = PlaybackUi(VOICE.id, isPlaying = true, positionMs = 3_000, durationMs = 7_400, speed = 1.5f)) }
        }.use { host ->
            assertTrue(host.hasText("1.5×"))
            host.nodeWithContentDescription("Playback speed 1.5x")
            assertTrue("elapsed and total stay what the media says", host.hasText("0:03 / 0:07"))
        }
    }

    @Test
    fun `should ask for the next speed when the chip is tapped`() {
        var cycled = 0
        ComposeSemanticsHost {
            MyApplicationTheme {
                bubble(
                    playback = PlaybackUi(VOICE.id, isPlaying = false, positionMs = 1_000, durationMs = 7_400),
                    onSpeedCycle = { cycled++ },
                )
            }
        }.use { host ->
            host.click(host.nodeWithContentDescription("Playback speed 1x"))

            assertEquals(1, cycled)
        }
    }

    @Test
    fun `should offer the track as a slider that seeks to the fraction it is set to`() {
        val seeks = mutableListOf<Float>()
        ComposeSemanticsHost {
            MyApplicationTheme {
                bubble(
                    playback = PlaybackUi(VOICE.id, isPlaying = true, positionMs = 3_700, durationMs = 7_400),
                    onSeek = { _, fraction -> seeks += fraction },
                )
            }
        }.use { host ->
            val slider = host.slider()
            assertEquals(0.5f, slider.config[SemanticsProperties.ProgressBarRangeInfo].current, 0.001f)
            assertFalse("not re-announced every tick while it plays", slider.config.contains(SemanticsProperties.StateDescription))

            slider.config[SemanticsActions.SetProgress].action!!(0.25f)

            assertEquals(listOf(0.25f), seeks)
        }
    }

    @Test
    fun `should say where a paused note stands`() {
        ComposeSemanticsHost {
            MyApplicationTheme { bubble(playback = PlaybackUi(VOICE.id, isPlaying = false, positionMs = 3_700, durationMs = 7_400)) }
        }.use { host ->
            assertEquals("0:04 / 0:07", host.slider().config[SemanticsProperties.StateDescription])
        }
    }

    @Test
    fun `should expose one slider and no second progress node on a note with no waveform`() {
        ComposeSemanticsHost {
            MyApplicationTheme { bubble(playback = PlaybackUi(VOICE.id, isPlaying = false, positionMs = 3_700, durationMs = 7_400), item = VOICE.copy(waveform = null)) }
        }.use { host ->
            assertEquals(1, host.nodes().count { it.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo) != null })
        }
    }

    @Test
    fun `should offer no slider on a note with no length that is not open`() {
        ComposeSemanticsHost {
            MyApplicationTheme { bubble(playback = null, item = VOICE.copy(durationMs = null)) }
        }.use { host ->
            assertTrue(host.nodes().none { it.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo) != null })
        }
    }

    @Test
    fun `should map a position to a fraction, mirrored under RTL, and zero for no width`() {
        assertEquals(0.25f, 25f.toFraction(width = 100, rtl = false), 0.001f)
        assertEquals(0.75f, 25f.toFraction(width = 100, rtl = true), 0.001f)
        assertEquals(1f, 250f.toFraction(width = 100, rtl = false), 0.001f)
        assertEquals(0f, 25f.toFraction(width = 0, rtl = false), 0.001f)
    }

    @Test
    fun `should offer the slider on a note that is not open yet, at the start`() {
        val seeks = mutableListOf<Float>()
        ComposeSemanticsHost {
            MyApplicationTheme { bubble(playback = null, onSeek = { _, fraction -> seeks += fraction }) }
        }.use { host ->
            val slider = host.slider()
            assertEquals(0f, slider.config[SemanticsProperties.ProgressBarRangeInfo].current, 0.001f)

            slider.config[SemanticsActions.SetProgress].action!!(0.8f)

            assertEquals(listOf(0.8f), seeks)
        }
    }

    @Test
    fun `should offer no slider on a note that cannot be played yet`() {
        ComposeSemanticsHost {
            MyApplicationTheme { bubble(playback = null, item = VOICE.copy(actions = setOf(AttachmentAction.DOWNLOAD), state = TransferState.REMOTE)) }
        }.use { host ->
            assertTrue(host.nodes().none { it.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo) != null })
        }
    }

    private fun ComposeSemanticsHost.slider(): SemanticsNode = nodes().single { it.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo) != null }

    @androidx.compose.runtime.Composable
    private fun bubble(
        playback: PlaybackUi?,
        item: AttachmentUi = VOICE,
        onSeek: (AttachmentUi, Float) -> Unit = { _, _ -> },
        onSpeedCycle: () -> Unit = {},
    ) {
        AttachmentItems(
            media = MediaSummary(listOf(item)),
            onBubble = Color.White,
            playback = playback,
            onAction = { _, _ -> },
            onSeek = onSeek,
            onSpeedCycle = onSpeedCycle,
        )
    }

    private companion object {
        val VOICE = AttachmentUi(
            id = "item-1",
            messageId = "message-1",
            kind = AttachmentKind.VOICE,
            claimedKind = AttachmentKind.VOICE,
            mediaType = "audio/mp4",
            sniffedType = "audio/mp4",
            shownMediaType = "audio/mp4",
            typeMismatch = false,
            aspectRatio = null,
            durationMs = 7_400,
            size = 40_000,
            name = null,
            waveform = List(40) { 20 + it },
            state = TransferState.AVAILABLE,
            progress = null,
            isOwn = false,
            previewRef = null,
            contentRef = null,
            actions = setOf(AttachmentAction.PLAY),
            status = null,
        )
    }
}
