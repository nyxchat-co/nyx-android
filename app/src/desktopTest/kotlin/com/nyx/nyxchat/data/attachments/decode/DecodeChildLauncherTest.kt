package com.nyx.nyxchat.data.attachments.decode

import com.nyx.nyxchat.data.attachments.decode.DecodeChildLauncher.Tier
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class DecodeChildLauncherTest {
    private val workDir = Files.createTempDirectory("decode-launcher").toFile()
    private val canary = Files.createTempFile("decode-canary", ".txt").toFile().apply { writeText("secret") }
    private val listener = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
    private val unixSocketFile = File(System.getenv("XDG_RUNTIME_DIR") ?: System.getProperty("java.io.tmpdir"), "nyx-probe-${ProcessHandle.current().pid()}.sock")
    private val launcher = DecodeChildLauncher(workDir, mainClass = "com.nyx.nyxchat.data.attachments.decode.SandboxProbeKt")
    private val nativeDir get() = launcher.nativeDir
    private val idleLauncher = DecodeChildLauncher(workDir, mainClass = "com.nyx.nyxchat.data.attachments.decode.IdleProbeKt")

    @After
    fun cleanUp() {
        listener.close()
        unixSocketFile.delete()
        canary.delete()
        workDir.deleteRecursively()
        nativeDir.deleteRecursively()
    }

    private val videoLauncher = DecodeChildLauncher(
        workDir,
        mainClass = "com.nyx.nyxchat.data.attachments.decode.SandboxProbeKt",
        macServices = listOf("com.apple.audio.AudioComponentRegistrar"),
        macIoKit = listOf("IOSurfaceRootUserClient"),
    )

    private fun probe(launcher: DecodeChildLauncher = this.launcher): Map<String, String> {
        val child = launcher.start(canary.path, listener.localPort.toString(), ProcessHandle.current().pid().toString(), unixSocketFile.path, launcher.nativeDir.path)
        try {
            child.outputStream.close()
            val line = child.inputStream.bufferedReader().readLine() ?: error("The child on ${launcher.tier} printed nothing")
            return line.split(" ").associate { it.substringBefore('=') to it.substringAfter('=') }
        } finally {
            child.destroyForcibly()
        }
    }

    @Test
    fun `a child in a network sandbox reaches no listener`() {
        assumeTrue(launcher.tier in setOf(Tier.MAC_SANDBOX, Tier.BWRAP, Tier.WINDOWS_APPCONTAINER))

        assertEquals("on ${launcher.tier}", "false", probe().getValue("network"))
    }

    @Test
    fun `a child that may open the video IOKit class and the audio service still reaches no listener, no file outside its folder and the runtime`() {
        assumeTrue(videoLauncher.tier == Tier.MAC_SANDBOX)

        val result = probe(videoLauncher)

        assertEquals("false", result.getValue("network"))
        assertEquals("false", result.getValue("read"))
        assertEquals("false", result.getValue("otherThread"))
    }

    @Test
    fun `a child in a sandbox connects to no UNIX socket of the user's session`() {
        assumeTrue(launcher.tier in setOf(Tier.MAC_SANDBOX, Tier.BWRAP, Tier.WINDOWS_APPCONTAINER))
        ServerSocketChannel.open(StandardProtocolFamily.UNIX).use { server ->
            server.bind(UnixDomainSocketAddress.of(unixSocketFile.toPath()))
            SocketChannel.open(StandardProtocolFamily.UNIX).use { it.connect(UnixDomainSocketAddress.of(unixSocketFile.toPath())) }

            assertEquals("on ${launcher.tier}", "false", probe().getValue("unix"))
        }
    }

    @Test
    fun `a child in a file sandbox reads nothing outside the runtime and its folder, from any thread`() {
        assumeTrue(launcher.tier in setOf(Tier.MAC_SANDBOX, Tier.BWRAP, Tier.WINDOWS_APPCONTAINER))

        val result = probe()
        assertEquals("on ${launcher.tier}", "false", result.getValue("read"))
        assertEquals("on ${launcher.tier}", "false", result.getValue("otherThread"))
    }

    @Test
    fun `a child in bubblewrap makes no user namespace of its own`() {
        assumeTrue(launcher.tier == Tier.BWRAP)
        assertEquals("this system lets a program outside make one", 0, ProcessBuilder(UNSHARE_USER).start().waitFor())

        assertEquals("false", probe().getValue("userns"))
    }

    @Test
    fun `a child in an AppContainer cannot open its parent for reading`() {
        assumeTrue(launcher.tier == Tier.WINDOWS_APPCONTAINER)

        assertEquals("false", probe().getValue("parent"))
    }

    @Test
    fun `a child in an AppContainer writes its own folder and not the one of the native library`() {
        assumeTrue(launcher.tier == Tier.WINDOWS_APPCONTAINER)

        val result = probe()

        assertEquals("true", result.getValue("work"))
        assertEquals("false", result.getValue("foreign"))
    }

    @Test
    fun `a native library that was changed is written again before the next child`() {
        assumeTrue(launcher.tier == Tier.WINDOWS_APPCONTAINER)
        idleLauncher.start().destroyForcibly()
        val library = File(nativeDir, "jnidispatch.dll")
        val genuine = library.readBytes()
        library.writeBytes(byteArrayOf(1, 2, 3))

        idleLauncher.start().destroyForcibly()

        assertTrue(genuine.contentEquals(library.readBytes()))
    }

    @Test
    fun `a child in a job object starts no process of its own`() {
        assumeTrue(launcher.tier == Tier.WINDOWS_APPCONTAINER)

        assertEquals("false", probe().getValue("spawn"))
    }

    @Test
    fun `a system without isolation starts no child`() {
        val bare = DecodeChildLauncher(workDir, os = "Plan9")

        assertEquals(Tier.NONE, bare.tier)
        assertThrows(IOException::class.java) { bare.start() }
    }

    @Test
    fun `a macOS profile opens the IOKit classes it is given and none otherwise`() {
        val java = File("/usr/bin/java")
        val plain = DecodeChildLauncher(workDir, os = "Mac OS X").macProfile(java, emptyList())
        val video = DecodeChildLauncher(workDir, os = "Mac OS X", macIoKit = listOf("IOSurfaceRootUserClient", "AGXAccelerator")).macProfile(java, emptyList())

        assertFalse(plain, "iokit" in plain)
        assertTrue(video, "(allow iokit-open (iokit-user-client-class \"IOSurfaceRootUserClient\") (iokit-user-client-class \"AGXAccelerator\"))" in video)
        assertFalse(video, "(allow iokit-open)" in video || "(allow mach-lookup)" in video)
    }

    @Test
    fun `a destroyed child is gone`() {
        val child = idleLauncher.start()

        child.destroyForcibly()

        assertTrue(child.waitFor(WAIT_SECONDS, TimeUnit.SECONDS))
    }

    @Test
    fun `children that start together hold none of each other's pipes`() {
        val starters = Executors.newFixedThreadPool(CHILDREN)
        val children = List(CHILDREN) { starters.submit<Process> { idleLauncher.start() } }.map { it.get(WAIT_SECONDS, TimeUnit.SECONDS) }
        try {
            children.forEach { child ->
                child.outputStream.close()
                val reply = CompletableFuture.supplyAsync { child.inputStream.readAllBytes() }.get(WAIT_SECONDS, TimeUnit.SECONDS)
                assertEquals("eof", reply.decodeToString().trim().lines().last())
            }
        } finally {
            children.forEach { it.destroyForcibly() }
            starters.shutdown()
        }
    }

    private companion object {
        const val CHILDREN = 3
        const val WAIT_SECONDS = 60L
    }
}
