package com.nyx.nyxchat.di

import com.nyx.nyxchat.domain.auth.isLockRefusal
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CoroutineExceptionHandler

/**
 * What the application scope does with a failure no `launch` caught: the key gate's refusal, which
 * a background job meets when it reaches the locked database, is logged and dropped, since the
 * lock ended its session on purpose and the next PIN starts it again. Anything else goes to the
 * thread's uncaught-exception handler, as it would with no handler here.
 */
fun lockAwareExceptionHandler(): CoroutineExceptionHandler = CoroutineExceptionHandler { _, failure ->
    if (failure.isLockRefusal()) {
        Logger.d("ApplicationScope", "A background job ended at the lock")
    } else {
        val thread = Thread.currentThread()
        (thread.uncaughtExceptionHandler ?: Thread.getDefaultUncaughtExceptionHandler())?.uncaughtException(thread, failure)
    }
}
