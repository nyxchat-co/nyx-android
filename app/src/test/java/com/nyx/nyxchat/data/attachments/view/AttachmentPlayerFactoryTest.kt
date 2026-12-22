package com.nyx.nyxchat.data.attachments.view

import android.content.Intent
import android.media.AudioManager
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.attachments.crypto.BlobCipher
import com.nyx.nyxchat.domain.attachment.model.AttachmentKind
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * [AttachmentPlayerFactory] and [AttachmentPlayers] (`docs/protocols/attachments.md`, "On the device"), on real
 * ExoPlayers: audio for media use that other apps cannot capture, a pause when the audio output
 * becomes noisy, only video and audio renderers, a media item with no metadata, no media session
 * library, and the registry that pauses and releases every player at the app lock.
 */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class AttachmentPlayerFactoryTest {

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var fake: FakeViewStore
    private val players = AttachmentPlayers()
    private val context get() = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        fake = FakeViewStore(folder.newFolder("no_backup"))
    }

    @After
    fun tearDown() {
        players.releaseAll()
    }

    @Test
    fun `a voice note plays as speech and a video as a movie, both for media use and not capturable by other apps`() {
        val voice = factory().create(ITEM, AttachmentKind.VOICE).audioAttributes
        val video = factory().create("item-2", AttachmentKind.VIDEO).audioAttributes

        assertEquals(C.USAGE_MEDIA, voice.usage)
        assertEquals(C.AUDIO_CONTENT_TYPE_SPEECH, voice.contentType)
        assertEquals(C.USAGE_MEDIA, video.usage)
        assertEquals(C.AUDIO_CONTENT_TYPE_MOVIE, video.contentType)
        assertEquals(C.ALLOW_CAPTURE_BY_SYSTEM, voice.allowedCapturePolicy)
        assertEquals(C.ALLOW_CAPTURE_BY_SYSTEM, video.allowedCapturePolicy)
    }

    @Test
    fun `a player holds its item's media item and no metadata`() {
        val player = factory().create(ITEM, AttachmentKind.VIDEO)

        val item = player.currentMediaItem!!
        assertEquals(BlobDataSource.uriFor(ITEM), item.localConfiguration!!.uri)
        assertEquals(MediaMetadata.EMPTY, item.mediaMetadata)
        assertEquals(MediaMetadata.EMPTY, player.mediaMetadata)
    }

    @Test
    fun `a player has video and audio renderers only`() {
        val player = factory().create(ITEM, AttachmentKind.VIDEO)

        val types = (0 until player.rendererCount).map { player.getRendererType(it) }.toSet()

        assertEquals(setOf(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_AUDIO), types)
    }

    @Test
    fun `audio becoming noisy pauses playback`() {
        // Given - a voice note that is playing
        val player = factory().create(ITEM, AttachmentKind.VOICE)
        player.playWhenReady = true

        // When - the headphones come out; the player registers its receiver on a background
        // thread, so the broadcast goes again until the player hears it or 5 s pass
        val deadline = System.currentTimeMillis() + 5_000
        while (player.playWhenReady && System.currentTimeMillis() < deadline) {
            context.sendBroadcast(Intent(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }

        // Then
        assertFalse(player.playWhenReady)
    }

    @Test
    fun `the registry pauses and releases every player it holds`() {
        // Given - two players, playing
        val voice = factory().create(ITEM, AttachmentKind.VOICE).apply { playWhenReady = true }
        val video = factory().create("item-2", AttachmentKind.VIDEO).apply { playWhenReady = true }
        assertEquals(2, players.size)

        // When
        players.releaseAll()

        // Then
        listOf(voice, video).forEach { player ->
            assertFalse(player.playWhenReady)
            assertTrue(player.isReleased)
        }
        assertEquals(0, players.size)
    }

    @Test
    fun `a player its screen releases leaves the registry`() {
        val player: ExoPlayer = factory().create(ITEM, AttachmentKind.VOICE)

        players.release(player)

        assertTrue(player.isReleased)
        assertEquals(0, players.size)
    }

    @Test
    fun `a screen that outlives the lock finds its player released and releases nothing twice`() {
        val player: ExoPlayer = factory().create(ITEM, AttachmentKind.VOICE)
        players.releaseAll()
        assertTrue(player.isReleased)

        // The screen's own close, after the lock: left alone, and no exception
        players.release(player)

        assertEquals(0, players.size)
    }

    @Test
    fun `the playback port opens through the factory and closes through the registry`() {
        val port = AttachmentPlaybackRepositoryImpl(factory(), players)

        val player = port.openPlayer(ITEM, AttachmentKind.VIDEO)
        assertEquals(1, players.size)

        port.closePlayer(player)

        assertTrue((player as ExoPlayer).isReleased)
        assertEquals(0, players.size)
    }

    @Test
    fun `images and files get no player`() {
        listOf(AttachmentKind.IMAGE, AttachmentKind.FILE).forEach { kind ->
            assertThrows("$kind", IllegalArgumentException::class.java) { factory().create(ITEM, kind) }
        }
        assertEquals(0, players.size)
    }

    @Test
    fun `no media session library is on the classpath`() {
        listOf("androidx.media3.session.MediaSession", "androidx.media3.session.MediaSessionService").forEach { name ->
            assertThrows("$name is on the classpath", ClassNotFoundException::class.java) {
                Class.forName(name, false, javaClass.classLoader)
            }
        }
    }

    private fun factory() = AttachmentPlayerFactory(context, { id -> BlobDataSource.Factory(id, fake.store, BlobCipher()) }, players)

    private companion object {
        const val ITEM = "item-1"
    }
}
