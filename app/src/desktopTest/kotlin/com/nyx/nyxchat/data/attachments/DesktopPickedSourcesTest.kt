package com.nyx.nyxchat.data.attachments

import com.nyx.nyxchat.data.attachments.media.VideoProbeOutcome
import com.nyx.nyxchat.data.attachments.media.VideoRefusal
import com.nyx.nyxchat.data.attachments.media.VideoTranscoder
import com.nyx.nyxchat.domain.attachment.model.PickedSourceKind
import com.nyx.nyxchat.domain.attachment.model.VideoCodecRequests
import com.nyx.nyxchat.domain.attachment.model.VideoSupport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.io.ByteArrayInputStream

class DesktopPickedSourcesTest {
    private val video = checkNotNull(DesktopPickedSourcesTest::class.java.getResourceAsStream("/video/base.mp4")) { "base.mp4" }.use { it.readBytes() }
    private val sources = mock<AttachmentSources> {
        on { describe("pick") } doReturn SourceDescription(null, null, video.size.toLong())
        on { open("pick") } doAnswer { ByteArrayInputStream(video) }
    }
    private val transcoder = mock<VideoTranscoder>()
    private val picked = DesktopPickedSources(sources, transcoder, Dispatchers.IO)

    @Before
    fun canSend() = VideoSupport.set(VideoSupport.FULL)

    @After
    fun forget() = VideoSupport.set(VideoSupport.NOT_CHECKED)

    /** Picks a video this computer cannot read, and answers the question it asks. */
    private fun pickAndAnswer(sendAsFile: Boolean): PickedSourceKind = runBlocking {
        whenever(transcoder.probe("pick")) doReturn VideoProbeOutcome.Refused(VideoRefusal.FAILED)
        val kind = async(Dispatchers.IO) { picked.inspect("pick").kind }
        withTimeout(10_000) { while (!VideoCodecRequests.choosing.value) delay(5) }
        assertFalse("The pick should wait for the answer", kind.isCompleted)
        VideoCodecRequests.choose(sendAsFile)
        withTimeout(10_000) { kind.await() }
    }

    @Test
    fun `should ask before sending a video it could not read as the file it is, and send it only on yes`() {
        assertEquals(PickedSourceKind.VIDEO_AS_FILE, pickAndAnswer(sendAsFile = true))
        assertEquals(PickedSourceKind.DECLINED, pickAndAnswer(sendAsFile = false))
    }
}
