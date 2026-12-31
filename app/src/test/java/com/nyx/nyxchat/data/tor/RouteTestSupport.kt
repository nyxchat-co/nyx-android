package com.nyx.nyxchat.data.tor

import com.nyx.nyxchat.data.local.preferences.KeyValueEditor
import com.nyx.nyxchat.data.local.preferences.KeyValueStore
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel

/**
 * A [KeyValueStore] kept in memory, for a test of what reads and writes the route choice without
 * Robolectric. [readFails] makes every read throw, as an unreadable encrypted file does; [commitFails]
 * makes `commit()` report that nothing was written.
 */
internal class FakeKeyValueStore : KeyValueStore {
    val values = mutableMapOf<String, Any?>()
    var readFails = false
    var commitFails = false

    /** How many writes have reached the preferences: a process that dies between two has one without the other. */
    var writes = 0

    private fun read(key: String, default: Any?): Any? {
        if (readFails) throw IllegalStateException("The preferences cannot be read")
        return if (values.containsKey(key)) values[key] else default
    }

    override val all: Map<String, Any?> get() = values.toMap()
    override fun getString(key: String, defaultValue: String?): String? = read(key, defaultValue) as String?
    override fun getInt(key: String, defaultValue: Int): Int = read(key, defaultValue) as Int
    override fun getLong(key: String, defaultValue: Long): Long = read(key, defaultValue) as Long
    override fun getBoolean(key: String, defaultValue: Boolean): Boolean = read(key, defaultValue) as Boolean
    override fun contains(key: String): Boolean = values.containsKey(key)

    override fun edit(): KeyValueEditor = object : KeyValueEditor {
        private val puts = mutableMapOf<String, Any?>()
        private val removed = mutableSetOf<String>()
        private var clear = false

        override fun putString(key: String, value: String?) = also { puts[key] = value }
        override fun putInt(key: String, value: Int) = also { puts[key] = value }
        override fun putLong(key: String, value: Long) = also { puts[key] = value }
        override fun putBoolean(key: String, value: Boolean) = also { puts[key] = value }
        override fun remove(key: String) = also { removed += key }
        override fun clear() = also { clear = true }

        override fun commit(): Boolean {
            if (commitFails) return false
            apply()
            return true
        }

        override fun apply() {
            writes++
            if (clear) values.clear()
            removed.forEach(values::remove)
            values.putAll(puts)
        }
    }
}

/** A route store over [preferences] with a level chosen: the clearnet one unless [torForAll], which is the Tor level. */
internal fun routeStore(torForAll: Boolean = false, preferences: FakeKeyValueStore = FakeKeyValueStore()): MediatorRouteStore {
    preferences.values[MediatorRouteStore.KEY_PRIVACY_LEVEL] = (if (torForAll) PrivacyLevel.TOR else PrivacyLevel.STANDARD).name
    return MediatorRouteStore(preferences)
}

/** [TorPorts] that record the isolation keys they were asked for and give the port of a proxy a test runs. */
internal class RecordingTorPorts(private val port: Int = 1) : TorPorts {
    val opened = java.util.concurrent.CopyOnWriteArrayList<String>()
    val closed = java.util.concurrent.CopyOnWriteArrayList<String>()

    @Volatile
    var running = true

    override suspend fun openPort(isolationKey: String): TorPort {
        if (!running) throw TorNotRunningException()
        opened += isolationKey
        return TorPort(port, 1, isolationKey)
    }

    override fun closePort(isolationKey: String) {
        closed += isolationKey
    }

    override fun isCurrent(port: TorPort): Boolean = running

    override fun socksLogin(port: TorPort) = fakeSocksLogin(port)
}

/**
 * The main account's side of Tor, built as the app builds it but on fakes: a [TorController] over a
 * [FakeTorEngine] (so holds, dormancy and stops are visible in `engine.calls`), and a [TorHttp] over
 * [RecordingTorPorts] (so the isolation keys are visible in `ports`).
 */
internal class MainRouteFixture(
    directory: java.io.File,
    proxyPort: Int = 1,
    hosts: OnionHosts = OnionFixtures.hosts,
    scope: kotlinx.coroutines.CoroutineScope,
) {
    val engine = FakeTorEngine()
    val controller = torControllerOf(engine, TorDirectories.under(directory), hosts)
    val ports = RecordingTorPorts(proxyPort)
    val torHttp = TorHttp(ports, hosts)
    val route = MainOnionRoute(controller, TorBridgeStore(com.nyx.nyxchat.data.attachments.transfer.InMemoryAutoDownloadPreferences()), torHttp, hosts, scope)

    /** What the engine was asked for with the word [prefix]: `stop`, `dormant:`, `start`. */
    fun calls(prefix: String) = engine.calls.filter { it.startsWith(prefix) }
}
