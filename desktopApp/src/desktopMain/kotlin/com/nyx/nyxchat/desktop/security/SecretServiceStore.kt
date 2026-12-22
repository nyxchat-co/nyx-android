package com.nyx.nyxchat.desktop.security

import com.nyx.nyxchat.desktop.shell.finishWithin
import java.io.IOException
import java.util.Base64

/**
 * [DeviceSecretStore] in the Secret Service (GNOME Keyring, KWallet) through `secret-tool`. The
 * secret travels over the tool's standard input and output, never its arguments, and as Base64
 * because the service holds text. With no `secret-tool` or no running service [available] is false.
 */
class SecretServiceStore(
    private val service: String,
    private val account: String,
    private val tool: String = "secret-tool",
) : DeviceSecretStore {
    private class Outcome(val exit: Int, val out: ByteArray, val err: ByteArray)

    override val available: Boolean by lazy {
        try {
            val probe = run(listOf("lookup", "service", service, "account", account))
            probe.err.isEmpty()
        } catch (e: IOException) {
            false
        }
    }

    override fun read(): ByteArray? {
        val found = run(listOf("lookup", "service", service, "account", account))
        if (found.exit != 0 || found.out.isEmpty()) return null
        return try {
            Base64.getDecoder().decode(found.out)
        } finally {
            found.out.fill(0)
        }
    }

    override fun write(secret: ByteArray) {
        val encoded = Base64.getEncoder().encode(secret)
        try {
            val stored = run(listOf("store", "--label=Nyx vault key", "service", service, "account", account), stdin = encoded)
            check(stored.exit == 0) { "Secret Service write failed: ${stored.exit}" }
        } finally {
            encoded.fill(0)
        }
    }

    override fun delete() {
        run(listOf("clear", "service", service, "account", account))
    }

    private fun run(args: List<String>, stdin: ByteArray? = null): Outcome {
        val process = ProcessBuilder(listOf(tool) + args).start()
        process.outputStream.use { if (stdin != null) it.write(stdin) }
        val finished = checkNotNull(process.finishWithin(TIMEOUT_SECONDS)) { "secret-tool did not finish" }
        return Outcome(finished.exit, finished.out, finished.err)
    }

    private companion object {
        const val TIMEOUT_SECONDS = 20L
    }
}
