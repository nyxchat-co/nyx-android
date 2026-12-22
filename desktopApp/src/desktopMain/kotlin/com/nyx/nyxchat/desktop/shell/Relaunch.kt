package com.nyx.nyxchat.desktop.shell

import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.domain.security.SessionLock
import com.nyx.nyxchat.domain.transfer.AppRestarter
import java.io.File
import java.lang.management.ManagementFactory
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.system.exitProcess

const val HANDOVER_FLAG = "--handover"

private const val LOG_FILE_ENV = "NYX_DESKTOP_LOG"

/**
 * How to start this app again: the packaged launcher that `jpackage` names in `jpackage.app-path`, or, from a build run, the same
 * JVM with the same class path and arguments.
 */
internal fun relaunchCommand(property: (String) -> String?, jvmArguments: List<String>): List<String> {
    val flag = listOf(HANDOVER_FLAG)
    property("jpackage.app-path")?.let { return listOf(it) + flag }
    val java = "${property("java.home")}/bin/java"
    val launch = checkNotNull(property("sun.java.command")) { "The launch command is unknown" }.split(' ').filter { it.isNotEmpty() }
    val entry = if (launch.first().endsWith(".jar")) listOf("-jar", launch.first()) else listOf("-cp", property("java.class.path").orEmpty(), launch.first())
    return listOf(java) + jvmArguments + entry + launch.drop(1).filter { it != HANDOVER_FLAG } + flag
}

/**
 * Locks, and restarts, by ending the process: a new one starts and this one exits, so nothing holds the database, the keys or the
 * Tor state afterwards. The new process is started with the [HANDOVER_FLAG] and waits for the instance lock this one gives up on exit.
 * A debug build's new process writes where this one does, or to the file `NYX_DESKTOP_LOG` names, so a lock does not cut the log. The exit happens whether or not the
 * new process could start: a session that cannot be closed stays open to no one.
 */
@Singleton
class DesktopRelauncher internal constructor(
    private val command: () -> List<String>,
    private val start: (List<String>) -> Unit,
    private val exit: () -> Unit,
) : SessionLock,
    AppRestarter {
    @Inject
    constructor() : this(
        command = { relaunchCommand(System::getProperty, ManagementFactory.getRuntimeMXBean().inputArguments) },
        start = { command ->
            val log = if (BuildConfig.DEBUG) System.getenv(LOG_FILE_ENV)?.takeIf { it.isNotBlank() }?.let { ProcessBuilder.Redirect.appendTo(File(it)) } ?: ProcessBuilder.Redirect.INHERIT else ProcessBuilder.Redirect.DISCARD
            ProcessBuilder(command).redirectInput(ProcessBuilder.Redirect.from(NULL_DEVICE)).redirectOutput(log).redirectError(log).start()
        },
        exit = { exitProcess(0) },
    )

    override fun lockNow() = relaunch()

    override fun restart() = relaunch()

    private fun relaunch() {
        try {
            start(command())
        } finally {
            exit()
        }
    }

    private companion object {
        val NULL_DEVICE = File(if (System.getProperty("os.name").startsWith("Windows")) "NUL" else "/dev/null")
    }
}
