package com.nyx.nyxchat.domain.gcall

/**
 * The newest key and index of each participant, kept across the key providers of one call. A reconnect makes a new provider, and
 * the keys set on the old one are lost with it, so every new provider is filled from here before the room connects. Not thread
 * safe: the media layers guard it with their own lock.
 */
class LatestFrameKeys {
    private val keys = HashMap<String, Pair<ByteArray, Int>>()

    fun put(pid: String, material: ByteArray, index: Int) {
        keys[pid] = material to index
    }

    fun remove(pid: String) {
        keys.remove(pid)
    }

    fun replay(into: (pid: String, material: ByteArray, index: Int) -> Unit) = keys.forEach { (pid, key) -> into(pid, key.first, key.second) }

    fun clear() = keys.clear()
}
