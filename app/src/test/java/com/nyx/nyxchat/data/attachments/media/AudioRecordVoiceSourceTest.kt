package com.nyx.nyxchat.data.attachments.media

import android.Manifest
import com.nyx.nyxchat.TestNyxChatApplication
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAudioRecord

/**
 * [AudioRecordVoiceSource] (`docs/protocols/attachments.md`, "On the device") against Robolectric's `AudioRecord`:
 * nothing opens without the `RECORD_AUDIO` grant; with it, mono 16-bit PCM at 16 kHz, read as
 * the platform hands it over; stopping and releasing are safe in any order and twice.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class AudioRecordVoiceSourceTest {

    private val application = RuntimeEnvironment.getApplication()

    @After
    fun tearDown() {
        ShadowAudioRecord.clearSource()
    }

    @Test
    fun `should open nothing without the RECORD_AUDIO grant`() {
        shadowOf(application).denyPermissions(Manifest.permission.RECORD_AUDIO)

        assertNull(AudioRecordVoiceSource.open(application))
    }

    @Test
    fun `should record mono 16-bit PCM at 16 kHz with the grant`() {
        // Given - the platform's microphone hands over a ramp
        shadowOf(application).grantPermissions(Manifest.permission.RECORD_AUDIO)
        ShadowAudioRecord.setSource(
            object : ShadowAudioRecord.AudioRecordSource {
                override fun readInShortArray(audioData: ShortArray, offsetInShorts: Int, sizeInShorts: Int, isBlocking: Boolean): Int {
                    for (index in 0 until sizeInShorts) audioData[offsetInShorts + index] = index.toShort()
                    return sizeInShorts
                }
            },
        )

        // When
        val source = checkNotNull(AudioRecordVoiceSource.open(application))
        source.start()
        val buffer = ShortArray(800)
        val read = source.read(buffer, 800)

        // Then
        assertEquals(16_000, source.sampleRate)
        assertEquals(800, read)
        assertArrayEquals(ShortArray(800) { it.toShort() }, buffer)

        // ...and it stops and goes in any order
        source.stop()
        source.release()
        source.stop()
        source.release()
    }
}
