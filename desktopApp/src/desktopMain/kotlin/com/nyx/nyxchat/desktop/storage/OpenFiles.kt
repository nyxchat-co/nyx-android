package com.nyx.nyxchat.desktop.storage

import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Inject
import javax.inject.Singleton

/** What holds a file of the data directory open or keeps its contents in memory: all of it is closed before a wipe deletes the files. */
@Singleton
class OpenFiles @Inject constructor() {
    private val open = CopyOnWriteArrayList<AutoCloseable>()

    fun <T : AutoCloseable> track(item: T): T = item.also { open += it }

    /** Closes everything tracked; one that fails to close does not keep the others open. */
    fun closeAll() {
        open.forEach { runCatching(it::close) }
        open.clear()
    }
}
