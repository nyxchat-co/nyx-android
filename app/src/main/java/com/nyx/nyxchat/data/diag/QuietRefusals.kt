package com.nyx.nyxchat.data.diag

import androidx.compose.runtime.MonotonicFrameClock
import com.nyx.nyxchat.domain.auth.isLockRefusal
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Keeps a refusal of the database ([isLockRefusal]) that no coroutine caught from ending the process: a
 * screen's one-shot read of a damaged page, or Room's own refresh as the lock closes the database. The
 * coroutine is over, and its scope goes on.
 *
 * kotlinx.coroutines finds this class as a service (`META-INF/services`) and asks it before the thread's
 * handler, which [install] makes leave out what this one took. A coroutine of a composition is not
 * taken: its failure stops the recomposer, and the user would be left with a frozen screen.
 */
class QuietRefusals :
    AbstractCoroutineContextElement(CoroutineExceptionHandler),
    CoroutineExceptionHandler {

    override fun handleException(context: CoroutineContext, exception: Throwable) {
        if (exception.isLockRefusal() && context[MonotonicFrameClock] == null) taken.set(exception)
    }

    companion object {
        private val taken = ThreadLocal<Throwable>()

        fun install() {
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, failure ->
                val quiet = taken.get() === failure
                taken.remove()
                if (!quiet) previous?.uncaughtException(thread, failure)
            }
        }
    }
}
