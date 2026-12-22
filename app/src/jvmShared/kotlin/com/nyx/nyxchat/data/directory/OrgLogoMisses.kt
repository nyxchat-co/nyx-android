package com.nyx.nyxchat.data.directory

import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The organisation logo URLs the mediator answered `404` for, kept in memory only so a row that
 * scrolls back into view does not ask over Tor again. The app lock and a refresh of the directory
 * empty it.
 */
@Singleton
class OrgLogoMisses @Inject constructor() {
    private val urls: MutableSet<String> = ConcurrentHashMap.newKeySet()

    operator fun contains(url: String) = url in urls

    fun add(url: String) {
        urls += url
    }

    fun clear() = urls.clear()
}
