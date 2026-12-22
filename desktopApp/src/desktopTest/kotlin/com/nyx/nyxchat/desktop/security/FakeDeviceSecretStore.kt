package com.nyx.nyxchat.desktop.security

/** An in-memory store. [reads] keeps every array handed out, by reference, so a test can see that the caller zeroed it. */
class FakeDeviceSecretStore(override val available: Boolean = true) : DeviceSecretStore {
    private var secret: ByteArray? = null

    val reads = mutableListOf<ByteArray>()
    var writes = 0
        private set

    val holdsSecret: Boolean get() = secret != null

    fun heldSecret(): ByteArray? = secret?.copyOf()

    override fun read(): ByteArray? = secret?.copyOf()?.also { reads += it }

    override fun write(secret: ByteArray) {
        writes++
        this.secret = secret.copyOf()
    }

    override fun delete() {
        secret = null
    }
}
