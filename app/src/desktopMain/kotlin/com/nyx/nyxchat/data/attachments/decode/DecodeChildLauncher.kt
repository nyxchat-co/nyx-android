package com.nyx.nyxchat.data.attachments.decode

import com.nyx.nyxchat.utils.logging.Logger
import com.sun.jna.Native
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Starts a decode-only entry point, [mainClass], in a new JVM of the app's own runtime and class path. The child gets an
 * empty environment, the vault's `decode` folder as its working and temporary directory, a small heap and no standard
 * error, and it is started inside the isolation of the system ([tier]); where there is none it does not start:
 *
 * - macOS: `sandbox-exec` with a profile that denies everything except what Apple's `bsd.sb` allows a plain process, the
 *   runtime, the class path and the native libraries for reading, and that folder for writing: no network, no home, and no Mach
 *   service but the [macServices] and no IOKit user client but the [macIoKit] ones the codec of the entry point needs.
 * - Linux: `bwrap` in new namespaces that see only the runtime and that folder, with no network, no abstract socket and no
 *   session bus or X server socket; Landlock cannot keep a child from `connect()` to a named UNIX socket, so no weaker
 *   tier exists and the child does not start without `bwrap`. From bubblewrap 0.8 on the child can make no user namespace of
 *   its own either.
 * - Windows: an AppContainer without capabilities, in a job object of its own ([WindowsAppContainerProcess]): no user
 *   file, no network and no process of its own. When it cannot start, the child does not start at all.
 */
class DecodeChildLauncher(
    private val workDir: File,
    private val os: String = System.getProperty("os.name"),
    private val mainClass: String = IMAGE_MAIN,
    private val macServices: List<String> = emptyList(),
    private val macIoKit: List<String> = emptyList(),
) {
    enum class Tier { MAC_SANDBOX, BWRAP, WINDOWS_APPCONTAINER, NONE }

    /** The folder of the native library of JNA that a Windows container reads, beside the decode folder. */
    internal val nativeDir: File get() = File(workDir.absoluteFile.parentFile, "${workDir.name}-native")

    val tier: Tier by lazy { chooseTier().also { Logger.d(TAG, "decode child isolation: $it") } }

    /** The options that keep the child from a user namespace of its own; empty where bubblewrap is older than 0.8 and has none. */
    private val namespaceLock: List<String> by lazy { NAMESPACE_LOCK.takeIf { works(bwrapProbe(it)) }.orEmpty() }

    private val mac = os.startsWith("Mac")
    private val windows = os.startsWith("Windows")
    private val linux = os.startsWith("Linux")

    /** Starts the child; [arguments] follow its main class. Throws [IOException] where the system offers no isolation. */
    fun start(vararg arguments: String): Process = start(emptyList(), *arguments)

    /** As [start], and the child may also read what is under [extraReadable], which must exist. */
    fun start(extraReadable: List<File>, vararg arguments: String): Process {
        val tier = tier
        if (tier == Tier.NONE) throw IOException(NO_ISOLATION)
        makeWorkDir()
        val javaHome = File(System.getProperty("java.home"))
        val java = File(javaHome, if (windows) "bin/java.exe" else "bin/java")
        val classPath = System.getProperty("java.class.path")
        val forwarded = FORWARDED_PROPERTIES.mapNotNull { name -> System.getProperty(name)?.let { name to it } } + jnaLibraryPath()
        val readable = readablePaths(javaHome, classPath, forwarded) + extraReadable.map { it.canonicalFile }
        val command = prefix(tier, java, readable) + listOf(java.path) + javaArguments(classPath, forwarded) + mainClass + arguments
        if (tier == Tier.WINDOWS_APPCONTAINER) return WindowsAppContainerProcess.start(command, workDir, containerEnvironment(), readable)
        val builder = ProcessBuilder(command)
        builder.environment().clear()
        builder.directory(workDir)
        builder.redirectError(ProcessBuilder.Redirect.DISCARD)
        return builder.start()
    }

    /** [command], a program that talks on its pipes and opens only what is under [readable], behind the Linux isolation of [tier]; unchanged off Linux, [IOException] on Linux without `bwrap`. */
    fun isolate(command: List<String>, readable: List<File>): List<String> {
        if (!linux) return command
        if (tier != Tier.BWRAP) throw IOException(NO_ISOLATION)
        makeWorkDir()
        return prefix(tier, File(command.first()), readable.filter { it.exists() }.map { it.canonicalFile }) + command
    }

    /**
     * A container cannot unpack the library JNA brings, so a run that names none in `jna.boot.library.path` hands it the one
     * JNA unpacked in this process, under the name JNA looks for, in [nativeDir]. That folder is the container's to read and
     * never to write, and the file in it is checked against the unpacked one before every child and written again when it
     * differs. Throws [IOException] when it still differs.
     */
    @Synchronized
    private fun jnaLibraryPath(): List<Pair<String, String>> {
        if (!windows || System.getProperty(JNA_BOOT_PATH) != null) return emptyList()
        val unpacked = Native.POINTER_SIZE.takeIf { it > 0 }?.let { System.getProperty("jnidispatch.path") }?.let(::File) ?: return emptyList()
        val library = File(nativeDir, "jnidispatch.dll")
        val expected = sha256(unpacked)
        if (!nativeDir.isDirectory && !nativeDir.mkdirs()) throw IOException("The folder of the native library cannot be made")
        if (!library.isFile || sha256(library) != expected) {
            unpacked.copyTo(library, overwrite = true)
            if (sha256(library) != expected) throw IOException("The native library of the decode child is not the one JNA unpacked")
        }
        return listOf(JNA_BOOT_PATH to nativeDir.path)
    }

    private fun sha256(file: File): String = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }

    private fun makeWorkDir() {
        if (!workDir.isDirectory && !workDir.mkdirs()) throw IOException("The decode folder cannot be made")
    }

    /** What Windows needs to make the container's own profile paths; the child's temporary folder is the decode folder whatever these say. */
    private fun containerEnvironment(): Map<String, String> = listOf("SystemRoot", "USERPROFILE", "LOCALAPPDATA", "APPDATA").mapNotNull { name -> System.getenv(name)?.let { name to it } }.toMap() + mapOf("TEMP" to workDir.path, "TMP" to workDir.path)

    private fun javaArguments(classPath: String, forwarded: List<Pair<String, String>>): List<String> = listOf(
        "-Xmx$HEAP",
        "-XX:-UsePerfData",
        "-XX:TieredStopAtLevel=1",
        "-XX:+ExitOnOutOfMemoryError",
        "-XX:+DisableAttachMechanism",
        "-Djava.awt.headless=true",
        "-Djava.io.tmpdir=${workDir.path}",
    ) + forwarded.map { (name, value) -> "-D$name=$value" } + listOf("-cp", classPath)

    private fun readablePaths(javaHome: File, classPath: String, forwarded: List<Pair<String, String>>): List<File> {
        val natives = forwarded.filter { it.first.endsWith(".path") }.flatMap { it.second.split(File.pathSeparator) }.filter { it.isNotEmpty() }.map(::File)
        val skikoCache = File(System.getProperty("user.home"), ".skiko")
        val classPathEntries = classPath.split(File.pathSeparator).filter { it.isNotEmpty() }.map(::File)
        return (listOf(javaHome) + classPathEntries + natives + skikoCache).filter { it.exists() }.map { it.canonicalFile }.distinct()
    }

    private fun prefix(tier: Tier, java: File, readable: List<File>): List<String> = when (tier) {
        Tier.MAC_SANDBOX -> listOf(SANDBOX_EXEC, "-p", macProfile(java, readable))
        Tier.BWRAP -> bwrapArguments(readable)
        Tier.WINDOWS_APPCONTAINER, Tier.NONE -> emptyList()
    }

    private fun chooseTier(): Tier = when {
        mac -> if (File(SANDBOX_EXEC).canExecute()) Tier.MAC_SANDBOX else Tier.NONE
        windows -> Tier.WINDOWS_APPCONTAINER
        !linux -> Tier.NONE
        works(bwrapProbe(emptyList())) -> Tier.BWRAP
        else -> Tier.NONE
    }

    private fun bwrapProbe(options: List<String>): List<String> = listOf(BWRAP, "--unshare-all") + options + listOf("--ro-bind", "/", "/", "--proc", "/proc", TRUE)

    private fun works(command: List<String>): Boolean {
        if (!File(command.first()).canExecute()) return false
        return try {
            val probe = ProcessBuilder(command).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
            probe.waitFor(PROBE_SECONDS, TimeUnit.SECONDS).also { if (!it) probe.destroyForcibly() } && probe.exitValue() == 0
        } catch (e: IOException) {
            false
        }
    }

    private fun bwrapArguments(readable: List<File>): List<String> {
        val arguments = mutableListOf(BWRAP, "--unshare-all", "--die-with-parent", "--new-session", "--proc", "/proc", "--dev", "/dev")
        arguments += namespaceLock
        SYSTEM_PATHS.forEach { arguments += listOf("--ro-bind-try", it, it) }
        readable.forEach { arguments += listOf("--ro-bind", it.path, it.path) }
        arguments += listOf("--bind", workDir.canonicalPath, workDir.canonicalPath, "--chdir", workDir.canonicalPath)
        return arguments
    }

    internal fun macProfile(java: File, readable: List<File>): String {
        fun quoted(path: String) = "\"" + path.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        return """
            (version 1)
            (deny default)
            (import "bsd.sb")
            (allow process-exec (literal ${quoted(java.canonicalPath)}))
            ${if (macServices.isEmpty()) "" else "(allow mach-lookup ${macServices.joinToString(" ") { "(global-name ${quoted(it)})" }})"}
            ${if (macIoKit.isEmpty()) "" else "(allow iokit-open ${macIoKit.joinToString(" ") { "(iokit-user-client-class ${quoted(it)})" }})"}
            (allow file-read* file-map-executable ${readable.joinToString(" ") { "(subpath ${quoted(it.path)})" }})
            (allow file-read* file-write* (subpath ${quoted(workDir.canonicalPath)}))
        """.trimIndent()
    }

    companion object {
        const val IMAGE_MAIN = "com.nyx.nyxchat.data.attachments.decode.DecodeChildMainKt"

        private const val TAG = "DecodeChild"
        private const val JNA_BOOT_PATH = "jna.boot.library.path"
        private const val HEAP = "512m"
        private const val PROBE_SECONDS = 5L
        private const val SANDBOX_EXEC = "/usr/bin/sandbox-exec"
        private const val NO_ISOLATION = "This system offers no isolation for a decode child"
        private const val BWRAP = "/usr/bin/bwrap"
        private const val TRUE = "/usr/bin/true"
        private val NAMESPACE_LOCK = listOf("--unshare-user", "--disable-userns")
        private val FORWARDED_PROPERTIES = listOf("skiko.library.path", "jna.boot.library.path", "jna.library.path", "jna.nosys", "user.home")

        /** Debian and Ubuntu reach some libraries, such as the libblas of their FFmpeg, through links in `/etc/alternatives`. */
        private val SYSTEM_PATHS = listOf("/usr", "/lib", "/lib64", "/lib32", "/etc/ld.so.cache", "/etc/alternatives")
    }
}
