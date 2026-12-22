package com.nyx.nyxchat.di

import kotlinx.coroutines.Dispatchers
import javax.inject.Qualifier

/**
 * The dispatcher for blocking work: JNI/UniFFI calls into Navia, Keystore operations, file I/O.
 *
 * Inject it rather than naming [Dispatchers.IO] at the call site, so a test can hand in a test
 * dispatcher and assert that the blocking call really ran off the caller's thread.
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class IoDispatcher

/**
 * The dispatcher for CPU-bound work: parsing, mapping and matching over a list, off the main thread.
 *
 * Injected for the same reason as [IoDispatcher].
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class DefaultDispatcher

/**
 * The serial dispatcher of the call media engine: every effect, link callback and timer of the
 * engine runs on it, one at a time. It is a view of [Dispatchers.IO] because the libwebrtc calls
 * the engine makes block on libwebrtc's signalling thread.
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class CallMediaDispatcher
