package com.nyx.nyxchat.data.attachments.media.video

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.TimeUnit

/** [ChildMediaDecodeSession] over a child that answers every access unit with a frame, through pipes that hold a few kilobytes. */
class ChildMediaDecodeSessionTest {

    private class FakeChild : Process() {
        private val toChild = PipedOutputStream()
        private val childIn = PipedInputStream(toChild, PIPE_BYTES)
        private val childOut = PipedOutputStream()
        private val parentIn = PipedInputStream(childOut, PIPE_BYTES)

        @Volatile private var dead = false

        init {
            Thread(::answer, "fake-child").apply { isDaemon = true }.start()
        }

        private fun answer() {
            try {
                while (!dead) {
                    when (val command = VideoDecodeWire.readCommand(childIn) ?: return) {
                        is DecodeCommand.Open -> VideoDecodeWire.writeOutput(childOut, DecodeOutput.Ready)
                        is DecodeCommand.Video -> VideoDecodeWire.writeOutput(childOut, DecodeOutput.Frame(command.epoch, command.ptsUs, EDGE, EDGE, ByteArray(EDGE * EDGE * 4)))
                        else -> Unit
                    }
                }
            } catch (e: IOException) {
                // The session closed its end
            }
        }

        override fun getOutputStream(): OutputStream = toChild

        override fun getInputStream(): InputStream = parentIn

        override fun getErrorStream(): InputStream = InputStream.nullInputStream()

        override fun waitFor(): Int = 0

        override fun exitValue(): Int = if (dead) 137 else throw IllegalThreadStateException()

        override fun isAlive(): Boolean = !dead

        override fun destroy() {
            dead = true
            killed = true
            childIn.close()
            parentIn.close()
        }

        @Volatile var killed = false
    }

    private val child = FakeChild()
    private val session = ChildMediaDecodeSession({ child }, stallMs = STALL_MS)

    @After
    fun closeSession() = session.close()

    @Test
    fun `should not fail a child for a pause in which the player collected nothing, however long`() {
        session.open(DecodeConfig(listOf(ByteArray(8)), listOf(ByteArray(4)), 4, EDGE, EDGE, EDGE, null))
        var failure: Throwable? = null
        val writer = Thread({
            try {
                repeat(UNITS) { session.submitVideo(0, it * 1_000L, ByteArray(UNIT_BYTES)) }
            } catch (e: IOException) {
                failure = e
            }
        }, "writer").apply { isDaemon = true }
        writer.start()

        Thread.sleep(STALL_MS * 4)
        assertTrue("The writer should be waiting on a full pipe", writer.isAlive)

        val collected = mutableListOf<DecodeOutput>()
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (collected.size < UNITS && System.nanoTime() < deadline) session.poll(50)?.let { collected += it }
        writer.join(5_000)

        assertEquals(null, failure)
        assertEquals(List(UNITS) { DecodeOutput.Frame::class.java }, collected.map { it.javaClass })
        assertTrue(!child.killed)
    }

    private companion object {
        const val STALL_MS = 300L
        const val EDGE = 64
        const val PIPE_BYTES = 4_096
        const val UNIT_BYTES = 2_000
        const val UNITS = 30
    }
}
