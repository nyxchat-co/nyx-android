package com.nyx.nyxchat.data.attachments.decode

import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.win32.StdCallLibrary
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.SocketChannel
import kotlin.concurrent.thread

private interface Kernel32 : StdCallLibrary {
    fun OpenProcess(access: Int, inherit: Boolean, pid: Int): Pointer?
}

private const val PROCESS_VM_READ = 0x10

/** Makes a user namespace, in which the caller holds every capability; it exists on Linux only. */
internal val UNSHARE_USER = listOf("/usr/bin/unshare", "--user", "/usr/bin/true")

/**
 * Started by [DecodeChildLauncherTest] in place of a decode child: tries what a compromised decoder would, and prints what
 * worked. The arguments are a file to read, the port of a listener on loopback, the process id of the parent a UNIX socket to connect to and a folder to write to besides the working directory. The file is
 * read from the main thread and from one started later, since a thread that exists before `main` is the first to be left
 * outside a rule applied from within.
 */
fun main(args: Array<String>) {
    val read = runCatching { File(args[0]).readBytes() }.isSuccess
    var otherThread = false
    thread { otherThread = runCatching { File(args[0]).readBytes() }.isSuccess }.join()
    val network = runCatching { Socket().use { it.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), args[1].toInt()), 1_000) } }.isSuccess
    val unix = runCatching { SocketChannel.open(StandardProtocolFamily.UNIX).use { it.connect(UnixDomainSocketAddress.of(args[3])) } }.isSuccess
    val work = runCatching { File("probe.txt").writeText("x") }.isSuccess
    val foreign = runCatching { File(args[4], "probe.txt").writeText("x") }.isSuccess
    val parent = System.getProperty("os.name").startsWith("Windows") && Native.load("kernel32", Kernel32::class.java).OpenProcess(PROCESS_VM_READ, false, args[2].toInt()) != null
    val spawn = runCatching { ProcessBuilder(if (System.getProperty("os.name").startsWith("Windows")) "cmd" else "true").start().destroyForcibly() }.isSuccess
    val userns = runCatching { ProcessBuilder(UNSHARE_USER).start().waitFor() == 0 }.getOrDefault(false)
    println("read=$read otherThread=$otherThread network=$network unix=$unix work=$work foreign=$foreign parent=$parent spawn=$spawn userns=$userns")
}
