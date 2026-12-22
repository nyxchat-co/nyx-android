package com.nyx.nyxchat.ui.chat.components

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.chat.PendingVoiceNote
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
 * The held voice note's player in the composer's strip (`docs/protocols/attachments.md`, "On the device"): a play or
 * pause control, the track as a slider a screen reader can set, the time in media time, the speed
 * chip once it is open, and the remove button; with no play callback it stays the label-only chip.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class PendingVoiceNotePlayerUiTest {

    @Test
    fun `should offer Play with the length and no speed chip before it is opened`() {
        ComposeSemanticsHost {
            MyApplicationTheme { strip(playback = null) }
        }.use { host ->
            host.nodeWithContentDescription("Play")
            assertTrue(host.hasText("0:07"))
            assertFalse(host.hasText("1×"))
            assertEquals(0f, host.slider().config[SemanticsProperties.ProgressBarRangeInfo].current, 0.001f)
        }
    }

    @Test
    fun `should ask to play when Play is tapped`() {
        var plays = 0
        ComposeSemanticsHost {
            MyApplicationTheme { strip(playback = null, onPlay = { plays++ }) }
        }.use { host ->
            host.click(host.nodeWithContentDescription("Play"))

            assertEquals(1, plays)
        }
    }

    @Test
    fun `should offer Pause and the speed while it plays, without announcing every tick`() {
        ComposeSemanticsHost {
            MyApplicationTheme { strip(playback = PlaybackUi(ID, isPlaying = true, positionMs = 3_700, durationMs = 7_400, speed = 1.5f)) }
        }.use { host ->
            host.nodeWithContentDescription("Pause")
            assertTrue(host.hasText("1.5×"))
            val slider = host.slider()
            assertEquals(0.5f, slider.config[SemanticsProperties.ProgressBarRangeInfo].current, 0.001f)
            assertFalse(slider.config.contains(SemanticsProperties.StateDescription))
        }
    }

    @Test
    fun `should say where a paused note stands, in media time`() {
        ComposeSemanticsHost {
            MyApplicationTheme { strip(playback = PlaybackUi(ID, isPlaying = false, positionMs = 3_700, durationMs = 7_400, speed = 2f)) }
        }.use { host ->
            host.nodeWithContentDescription("Play")
            assertEquals("0:04 / 0:07", host.slider().config[SemanticsProperties.StateDescription])
        }
    }

    @Test
    fun `should seek to the fraction the track is set to`() {
        val seeks = mutableListOf<Float>()
        ComposeSemanticsHost {
            MyApplicationTheme { strip(playback = null, onSeek = { seeks += it }) }
        }.use { host ->
            host.slider().config[SemanticsActions.SetProgress].action!!(0.25f)

            assertEquals(listOf(0.25f), seeks)
        }
    }

    @Test
    fun `should ask for the next speed when the chip is tapped`() {
        var cycled = 0
        ComposeSemanticsHost {
            MyApplicationTheme {
                strip(playback = PlaybackUi(ID, isPlaying = false, positionMs = 0, durationMs = 7_400), onSpeedCycle = { cycled++ })
            }
        }.use { host ->
            host.click(host.nodeWithContentDescription("Playback speed 1x"))

            assertEquals(1, cycled)
        }
    }

    @Test
    fun `should remove the note from its own button`() {
        var removed = 0
        ComposeSemanticsHost {
            MyApplicationTheme { strip(playback = null, onRemove = { removed++ }) }
        }.use { host ->
            host.click(host.nodeWithContentDescription("Remove Voice message 0:07"))

            assertEquals(1, removed)
        }
    }

    @Test
    fun `should stay a label with no player when nothing plays it`() {
        ComposeSemanticsHost {
            MyApplicationTheme {
                AttachmentSelectionStrip(
                    items = emptyList(),
                    onRemove = {},
                    onSendAsFileChange = { _, _ -> },
                    voiceNote = NOTE,
                )
            }
        }.use { host ->
            assertTrue(host.nodes().none { it.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo) != null })
            assertTrue(host.hasText("Voice message 0:07"))
        }
    }

    private fun ComposeSemanticsHost.slider(): SemanticsNode = nodes().single { it.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo) != null }

    @androidx.compose.runtime.Composable
    private fun strip(
        playback: PlaybackUi?,
        onPlay: () -> Unit = {},
        onSeek: (Float) -> Unit = {},
        onSpeedCycle: () -> Unit = {},
        onRemove: () -> Unit = {},
    ) {
        AttachmentSelectionStrip(
            items = emptyList(),
            onRemove = {},
            onSendAsFileChange = { _, _ -> },
            voiceNote = NOTE,
            onRemoveVoiceNote = onRemove,
            voicePlayback = { playback },
            onVoicePlay = onPlay,
            onVoiceSeek = onSeek,
            onVoiceSpeedCycle = onSpeedCycle,
        )
    }

    private companion object {
        const val ID = "draft-1"
        val NOTE = PendingVoiceNote(durationMs = 7_400, id = ID, waveform = List(40) { 20 + it })
    }
}
