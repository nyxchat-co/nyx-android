package com.nyx.nyxchat.data.attachments.view

import android.content.Context
import coil3.memory.MemoryCache
import com.nyx.nyxchat.data.directory.OrgLogoMisses
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The memory cache of the app's Coil ImageLoader, held here so the app lock can empty it
 * (`docs/protocols/attachments.md`, "On the device"): decoded attachment images may stay in memory while the app
 * is unlocked, and are gone from it at the lock. The ImageLoader has no other memory cache, so the
 * avatars and logos in it go at the lock too.
 *
 * A request still running at the lock puts its bitmap in after the cache was emptied. [generation]
 * counts the times [clear] ran, so that request sees it changed and takes the bitmap out again
 * ([AttachmentRequestInterceptor]).
 *
 * The organisation logos the mediator has no picture for ([OrgLogoMisses]) are forgotten with it.
 *
 * The cache is built on first use, with Coil's default sizes; [clear] before that builds nothing.
 */
@Singleton
class AttachmentMemoryCache internal constructor(build: () -> MemoryCache, private val logoMisses: OrgLogoMisses) {

    @Inject
    constructor(@ApplicationContext context: Context, logoMisses: OrgLogoMisses = OrgLogoMisses()) : this({ MemoryCache.Builder().maxSizePercent(context).build() }, logoMisses)

    private val memoryCache = lazy(build)

    private val clears = AtomicInteger()

    /** The cache, built now if it was not yet. */
    fun cache(): MemoryCache = memoryCache.value

    /** How many times [clear] has run. */
    internal fun generation(): Int = clears.get()

    /**
     * Empties the cache, the weakly held bitmaps included. Safe from any thread.
     *
     * The generation moves before the cache empties, so a bitmap put in at any point after the
     * move is seen by its request, and one put in before it goes with the emptying.
     */
    fun clear() {
        clears.incrementAndGet()
        logoMisses.clear()
        if (memoryCache.isInitialized()) memoryCache.value.clear()
    }

    /** Takes [key] out of the cache; nothing when the cache was never built. */
    internal fun remove(key: MemoryCache.Key) {
        if (memoryCache.isInitialized()) memoryCache.value.remove(key)
    }
}
