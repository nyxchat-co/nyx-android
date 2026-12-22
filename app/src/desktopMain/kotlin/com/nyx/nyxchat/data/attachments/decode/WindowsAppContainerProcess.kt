package com.nyx.nyxchat.data.attachments.decode

import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.Structure.FieldOrder
import com.sun.jna.WString
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.LongByReference
import com.sun.jna.ptr.PointerByReference
import com.sun.jna.win32.StdCallLibrary
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/**
 * Starts a command in an AppContainer that holds no capability: its token carries no user SID, so it opens none of the
 * user's files and the vault with them, and it has no network, loopback included. It reads what [start] grants it
 * (the runtime and the class path) and writes one folder. Standard input and output are pipes the app holds the other
 * ends of; standard error is NUL. The child inherits those three handles and no others, so one decode never holds
 * another's pipes, and it runs alone in a job object that kills it when the job closes, lets it start no further
 * process and ends it on an unhandled exception.
 */
internal object WindowsAppContainerProcess {
    @FieldOrder(
        "cb", "reserved", "desktop", "title", "x", "y", "xSize", "ySize", "xCountChars", "yCountChars", "fillAttribute",
        "flags", "showWindow", "reserved2Size", "reserved2", "stdInput", "stdOutput", "stdError", "attributeList",
    )
    class StartupInfoEx : Structure() {
        @JvmField var cb: Int = 0

        @JvmField var reserved: Pointer? = null

        @JvmField var desktop: Pointer? = null

        @JvmField var title: Pointer? = null

        @JvmField var x: Int = 0

        @JvmField var y: Int = 0

        @JvmField var xSize: Int = 0

        @JvmField var ySize: Int = 0

        @JvmField var xCountChars: Int = 0

        @JvmField var yCountChars: Int = 0

        @JvmField var fillAttribute: Int = 0

        @JvmField var flags: Int = 0

        @JvmField var showWindow: Short = 0

        @JvmField var reserved2Size: Short = 0

        @JvmField var reserved2: Pointer? = null

        @JvmField var stdInput: Pointer? = null

        @JvmField var stdOutput: Pointer? = null

        @JvmField var stdError: Pointer? = null

        @JvmField var attributeList: Pointer? = null
    }

    @FieldOrder("process", "thread", "processId", "threadId")
    class ProcessInformation : Structure() {
        @JvmField var process: Pointer? = null

        @JvmField var thread: Pointer? = null

        @JvmField var processId: Int = 0

        @JvmField var threadId: Int = 0
    }

    private interface Kernel32 : StdCallLibrary {
        fun CreatePipe(read: PointerByReference, write: PointerByReference, attributes: Pointer?, size: Int): Boolean

        fun SetHandleInformation(handle: Pointer, mask: Int, flags: Int): Boolean

        fun CreateFileW(name: WString, access: Int, share: Int, attributes: Pointer?, disposition: Int, flags: Int, template: Pointer?): Pointer?

        fun ReadFile(handle: Pointer, buffer: Pointer, count: Int, read: IntByReference, overlapped: Pointer?): Boolean

        fun WriteFile(handle: Pointer, buffer: Pointer, count: Int, written: IntByReference, overlapped: Pointer?): Boolean

        fun WaitForSingleObject(handle: Pointer, millis: Int): Int

        fun GetExitCodeProcess(handle: Pointer, code: IntByReference): Boolean

        fun CancelIoEx(handle: Pointer, overlapped: Pointer?): Boolean

        fun CloseHandle(handle: Pointer): Boolean

        fun LocalFree(memory: Pointer?): Pointer?

        fun CreateProcessW(
            application: WString?,
            commandLine: Pointer,
            processAttributes: Pointer?,
            threadAttributes: Pointer?,
            inheritHandles: Boolean,
            flags: Int,
            environment: Pointer?,
            directory: WString?,
            startup: StartupInfoEx,
            information: ProcessInformation,
        ): Boolean

        fun ResumeThread(thread: Pointer): Int

        fun CreateJobObjectW(attributes: Pointer?, name: WString?): Pointer?

        fun SetInformationJobObject(job: Pointer, informationClass: Int, information: Pointer, length: Int): Boolean

        fun AssignProcessToJobObject(job: Pointer, process: Pointer): Boolean

        fun TerminateJobObject(job: Pointer, code: Int): Boolean

        fun InitializeProcThreadAttributeList(list: Pointer?, count: Int, flags: Int, size: LongByReference): Boolean

        fun UpdateProcThreadAttribute(list: Pointer, flags: Int, attribute: Long, value: Pointer, size: Long, previous: Pointer?, returned: Pointer?): Boolean

        fun DeleteProcThreadAttributeList(list: Pointer)
    }

    private interface Advapi32 : StdCallLibrary {
        fun FreeSid(sid: Pointer): Pointer?

        fun GetNamedSecurityInfoW(name: WString, type: Int, information: Int, owner: Pointer?, group: Pointer?, dacl: PointerByReference, sacl: Pointer?, descriptor: PointerByReference): Int

        fun SetEntriesInAclW(count: Int, entries: Pointer, oldAcl: Pointer?, newAcl: PointerByReference): Int

        fun SetNamedSecurityInfoW(name: WString, type: Int, information: Int, owner: Pointer?, group: Pointer?, dacl: Pointer?, sacl: Pointer?): Int
    }

    private interface Userenv : StdCallLibrary {
        fun CreateAppContainerProfile(name: WString, displayName: WString, description: WString, capabilities: Pointer?, capabilityCount: Int, sid: PointerByReference): Int

        fun DeriveAppContainerSidFromAppContainerName(name: WString, sid: PointerByReference): Int
    }

    private val kernel32 by lazy { Native.load("kernel32", Kernel32::class.java) }
    private val advapi32 by lazy { Native.load("advapi32", Advapi32::class.java) }
    private val userenv by lazy { Native.load("userenv", Userenv::class.java) }

    private const val CONTAINER_NAME = "nyx.decode"
    private const val HANDLE_FLAG_INHERIT = 1
    private const val STARTF_USESTDHANDLES = 0x100
    private const val CREATE_SUSPENDED = 0x4
    private const val CREATE_UNICODE_ENVIRONMENT = 0x400
    private const val EXTENDED_STARTUPINFO_PRESENT = 0x80000
    private const val CREATE_NO_WINDOW = 0x08000000
    private const val PROC_THREAD_ATTRIBUTE_HANDLE_LIST = 0x20002L
    private const val PROC_THREAD_ATTRIBUTE_SECURITY_CAPABILITIES = 0x20009L
    private const val GENERIC_WRITE = 0x40000000
    private const val FILE_SHARE_READ_WRITE = 3
    private const val OPEN_EXISTING = 3
    private const val INVALID_HANDLE = -1L
    private const val STILL_ACTIVE = 259
    private const val WAIT_OBJECT_0 = 0
    private const val INFINITE = -1
    private const val PIPE_BUFFER = 64 * 1024
    private const val TERMINATE_WAIT_MS = 5_000

    private const val JOB_EXTENDED_LIMIT_INFORMATION = 9
    private const val JOB_EXTENDED_LIMIT_SIZE = 144
    private const val JOB_LIMIT_FLAGS_OFFSET = 16L
    private const val JOB_ACTIVE_PROCESS_LIMIT_OFFSET = 40L
    private const val JOB_LIMIT_ACTIVE_PROCESS = 0x8
    private const val JOB_LIMIT_DIE_ON_UNHANDLED_EXCEPTION = 0x400
    private const val JOB_LIMIT_KILL_ON_JOB_CLOSE = 0x2000

    private const val SE_FILE_OBJECT = 1
    private const val DACL_SECURITY_INFORMATION = 4
    private const val GRANT_ACCESS = 1
    private const val SUB_CONTAINERS_AND_OBJECTS_INHERIT = 3
    private const val FILE_READ_AND_EXECUTE = 0x1200A9
    private const val FILE_ALL_ACCESS = 0x1F01FF
    private const val TRUSTEE_IS_SID = 0
    private const val TRUSTEE_IS_UNKNOWN = 0
    private const val EXPLICIT_ACCESS_SIZE = 48L
    private const val ATTRIBUTE_COUNT = 2
    private const val SECURITY_CAPABILITIES_SIZE = 24L

    private val granted = mutableSetOf<Pair<String, Int>>()

    /**
     * Starts [command] in [directory] with only [environment]. The container may read [readable] and write [directory]; the
     * grants stay on those files, and a grant the user cannot make (a system folder, which already admits every
     * AppContainer to read) is skipped. Throws [IOException] when the container cannot be made or the process not started.
     */
    @Synchronized
    fun start(command: List<String>, directory: File, environment: Map<String, String>, readable: List<File>): Process {
        val handles = mutableListOf<Pointer>()
        val sid = containerSid()
        try {
            readable.forEach { allow(it, sid, FILE_READ_AND_EXECUTE) }
            allow(directory, sid, FILE_ALL_ACCESS)
            val (childIn, parentOut) = pipe(handles)
            val (parentIn, childOut) = pipe(handles)
            val nul = checkNotNull(kernel32.CreateFileW(WString("NUL"), GENERIC_WRITE, FILE_SHARE_READ_WRITE, null, OPEN_EXISTING, 0, null)).also {
                if (Pointer.nativeValue(it) == INVALID_HANDLE) throw IOException("NUL cannot be opened: ${Native.getLastError()}")
                handles += it
            }
            val inherited = listOf(childIn, childOut, nul)
            val job = jobObject().also { handles += it }
            val information = ProcessInformation()
            Attributes(sid, inherited).use { attributes ->
                val startup = StartupInfoEx().apply {
                    cb = size()
                    flags = STARTF_USESTDHANDLES
                    stdInput = childIn
                    stdOutput = childOut
                    stdError = nul
                    attributeList = attributes.list
                }
                val commandLine = wide(commandLine(command))
                val environmentBlock = environmentBlock(environment)
                val started = inheritable(inherited) {
                    kernel32.CreateProcessW(
                        null, commandLine, null, null, true,
                        CREATE_NO_WINDOW or CREATE_UNICODE_ENVIRONMENT or EXTENDED_STARTUPINFO_PRESENT or CREATE_SUSPENDED,
                        environmentBlock, WString(directory.path), startup, information,
                    )
                }
                if (!started) throw IOException("CreateProcess failed: ${Native.getLastError()}")
            }
            val process = checkNotNull(information.process)
            val thread = checkNotNull(information.thread)
            try {
                if (!kernel32.AssignProcessToJobObject(job, process)) throw IOException("AssignProcessToJobObject failed: ${Native.getLastError()}")
                if (kernel32.ResumeThread(thread) == -1) throw IOException("ResumeThread failed: ${Native.getLastError()}")
            } catch (e: IOException) {
                kernel32.TerminateJobObject(job, 1)
                kernel32.CloseHandle(process)
                throw e
            } finally {
                kernel32.CloseHandle(thread)
            }
            inherited.forEach {
                kernel32.CloseHandle(it)
                handles -= it
            }
            handles -= job
            handles -= parentIn
            handles -= parentOut
            return ContainedProcess(Handle(process), Handle(job), Handle(parentOut), Handle(parentIn))
        } catch (e: RuntimeException) {
            throw IOException("The decode container could not be started", e)
        } finally {
            advapi32.FreeSid(sid)
            handles.forEach { kernel32.CloseHandle(it) }
        }
    }

    private fun containerSid(): Pointer {
        val sid = PointerByReference()
        val created = userenv.CreateAppContainerProfile(WString(CONTAINER_NAME), WString("Nyx decode"), WString("Decodes what a contact sends"), null, 0, sid)
        if (created != 0) {
            val derived = userenv.DeriveAppContainerSidFromAppContainerName(WString(CONTAINER_NAME), sid)
            if (derived != 0) throw IOException("The AppContainer SID is unavailable: $derived")
        }
        return sid.value
    }

    /** Grants are kept per path in its long form and per access, so a read grant never stands in for a write grant and a short and a long spelling of one folder are one. */
    private fun allow(path: File, sid: Pointer, access: Int) {
        val real = path.toPath().toRealPath().toFile()
        if (!granted.add(real.path to access)) return
        val name = WString(real.path)
        val old = PointerByReference()
        val descriptor = PointerByReference()
        if (advapi32.GetNamedSecurityInfoW(name, SE_FILE_OBJECT, DACL_SECURITY_INFORMATION, null, null, old, null, descriptor) != 0) return
        val entry = Memory(EXPLICIT_ACCESS_SIZE).apply {
            clear()
            setInt(0, access)
            setInt(4, GRANT_ACCESS)
            setInt(8, if (real.isDirectory) SUB_CONTAINERS_AND_OBJECTS_INHERIT else 0)
            setInt(28, TRUSTEE_IS_SID)
            setInt(32, TRUSTEE_IS_UNKNOWN)
            setPointer(40, sid)
        }
        val merged = PointerByReference()
        try {
            if (advapi32.SetEntriesInAclW(1, entry, old.value, merged) != 0) return
            advapi32.SetNamedSecurityInfoW(name, SE_FILE_OBJECT, DACL_SECURITY_INFORMATION, null, null, merged.value, null)
        } finally {
            kernel32.LocalFree(merged.value)
            kernel32.LocalFree(descriptor.value)
        }
    }

    private fun jobObject(): Pointer {
        val job = kernel32.CreateJobObjectW(null, null) ?: throw IOException("CreateJobObject failed: ${Native.getLastError()}")
        val limits = Memory(JOB_EXTENDED_LIMIT_SIZE.toLong()).apply {
            clear()
            setInt(JOB_LIMIT_FLAGS_OFFSET, JOB_LIMIT_ACTIVE_PROCESS or JOB_LIMIT_DIE_ON_UNHANDLED_EXCEPTION or JOB_LIMIT_KILL_ON_JOB_CLOSE)
            setInt(JOB_ACTIVE_PROCESS_LIMIT_OFFSET, 1)
        }
        if (!kernel32.SetInformationJobObject(job, JOB_EXTENDED_LIMIT_INFORMATION, limits, JOB_EXTENDED_LIMIT_SIZE)) {
            kernel32.CloseHandle(job)
            throw IOException("SetInformationJobObject failed: ${Native.getLastError()}")
        }
        return job
    }

    /** The two attributes of the child: the container it runs in and the three handles it inherits. */
    private class Attributes(sid: Pointer, inherited: List<Pointer>) : AutoCloseable {
        private val capabilities = Memory(SECURITY_CAPABILITIES_SIZE).apply {
            clear()
            setPointer(0, sid)
        }
        private val handleList = Memory((inherited.size * Native.POINTER_SIZE).toLong()).apply {
            inherited.forEachIndexed { index, handle -> setPointer((index * Native.POINTER_SIZE).toLong(), handle) }
        }
        val list: Memory

        init {
            val size = LongByReference()
            kernel32.InitializeProcThreadAttributeList(null, ATTRIBUTE_COUNT, 0, size)
            list = Memory(size.value)
            if (!kernel32.InitializeProcThreadAttributeList(list, ATTRIBUTE_COUNT, 0, size)) throw IOException("InitializeProcThreadAttributeList failed: ${Native.getLastError()}")
            if (!kernel32.UpdateProcThreadAttribute(list, 0, PROC_THREAD_ATTRIBUTE_SECURITY_CAPABILITIES, capabilities, SECURITY_CAPABILITIES_SIZE, null, null)) throw IOException("The container attribute was refused: ${Native.getLastError()}")
            if (!kernel32.UpdateProcThreadAttribute(list, 0, PROC_THREAD_ATTRIBUTE_HANDLE_LIST, handleList, handleList.size(), null, null)) throw IOException("The handle list was refused: ${Native.getLastError()}")
        }

        override fun close() = kernel32.DeleteProcThreadAttributeList(list)
    }

    /** The read and the write end of a pipe; neither is inheritable until the caller marks the child's. */
    private fun pipe(handles: MutableList<Pointer>): Pair<Pointer, Pointer> {
        val read = PointerByReference()
        val write = PointerByReference()
        if (!kernel32.CreatePipe(read, write, null, PIPE_BUFFER)) throw IOException("CreatePipe failed: ${Native.getLastError()}")
        handles += read.value
        handles += write.value
        return read.value to write.value
    }

    /** Runs [action] with [handles] inheritable and no longer than that, so a process another thread starts meanwhile does not inherit them. */
    private fun <T> inheritable(handles: List<Pointer>, action: () -> T): T {
        handles.forEach { if (!kernel32.SetHandleInformation(it, HANDLE_FLAG_INHERIT, HANDLE_FLAG_INHERIT)) throw IOException("SetHandleInformation failed: ${Native.getLastError()}") }
        try {
            return action()
        } finally {
            handles.forEach { kernel32.SetHandleInformation(it, HANDLE_FLAG_INHERIT, 0) }
        }
    }

    private fun commandLine(command: List<String>): String = command.joinToString(" ") { argument ->
        if (argument.isNotEmpty() && argument.none { it == ' ' || it == '\t' || it == '"' }) {
            argument
        } else {
            "\"" + argument.replace(Regex("(\\\\*)\""), "$1$1\\\\\"").replace(Regex("(\\\\+)$"), "$1$1") + "\""
        }
    }

    private fun wide(text: String): Memory {
        val bytes = (text + "\u0000").toByteArray(Charsets.UTF_16LE)
        return Memory(bytes.size.toLong()).also { it.write(0, bytes, 0, bytes.size) }
    }

    private fun environmentBlock(environment: Map<String, String>): Memory = wide(environment.entries.joinToString("") { "${it.key}=${it.value}\u0000" } + "\u0000")

    /** A handle that is read, written and closed under one lock: a close waits for the calls in flight, which it cancels, so none of them meets a handle number the system has reused. */
    private class Handle(private val value: Pointer) {
        private val lock = ReentrantReadWriteLock()

        @Volatile
        private var closing = false
        private var closed = false

        /** The result of [block], or null once the handle is closed. */
        fun <T : Any> use(block: (Pointer) -> T): T? = lock.read {
            if (closed || closing) null else block(value)
        }

        fun close() {
            closing = true
            kernel32.CancelIoEx(value, null)
            lock.write {
                if (!closed) {
                    closed = true
                    kernel32.CloseHandle(value)
                }
            }
        }
    }

    private class ContainedProcess(private val process: Handle, private val job: Handle, private val input: Handle, private val output: Handle) : Process() {
        @Volatile
        private var exit: Int? = null

        private val writer = object : OutputStream() {
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

            override fun write(b: ByteArray, off: Int, len: Int) {
                val buffer = Memory(len.toLong().coerceAtLeast(1)).also { it.write(0, b, off, len) }
                var done = 0
                input.use { pipe ->
                    while (done < len) {
                        val written = IntByReference()
                        if (!kernel32.WriteFile(pipe, buffer.share(done.toLong()), len - done, written, null)) throw IOException("The pipe is closed")
                        done += written.value
                    }
                } ?: throw IOException("The pipe is closed")
            }

            override fun close() = input.close()
        }

        private val reader = object : InputStream() {
            override fun read(): Int {
                val one = ByteArray(1)
                return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (len == 0) return 0
                val buffer = Memory(len.toLong())
                val count = IntByReference()
                if (output.use { pipe -> kernel32.ReadFile(pipe, buffer, len, count, null) && count.value > 0 } != true) return -1
                buffer.read(0, b, off, count.value)
                return count.value
            }

            override fun close() = output.close()
        }

        override fun getOutputStream(): OutputStream = writer

        override fun getInputStream(): InputStream = reader

        override fun getErrorStream(): InputStream = ByteArrayInputStream(ByteArray(0))

        override fun waitFor(): Int {
            if (exit == null) process.use { kernel32.WaitForSingleObject(it, INFINITE) }
            return exitValue()
        }

        override fun waitFor(timeout: Long, unit: TimeUnit): Boolean {
            if (exit != null) return true
            val millis = unit.toMillis(timeout).coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
            return process.use { kernel32.WaitForSingleObject(it, millis) }.let { it == null || it == WAIT_OBJECT_0 }
        }

        @Synchronized
        override fun exitValue(): Int {
            exit?.let { return it }
            val code = IntByReference()
            if (process.use { kernel32.GetExitCodeProcess(it, code) } != true || code.value == STILL_ACTIVE) throw IllegalThreadStateException("The process has not exited")
            process.close()
            job.close()
            return code.value.also { exit = it }
        }

        override fun destroy() {
            if (exit != null) return
            job.use { kernel32.TerminateJobObject(it, 1) }
            if (process.use { kernel32.WaitForSingleObject(it, TERMINATE_WAIT_MS) } == WAIT_OBJECT_0) exitValue()
        }
    }
}
