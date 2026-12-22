package com.nyx.nyxchat.data.call.rust

import com.nyx.nyxchat.utils.logging.Logger

/** Runs the body of a callback the native call library invokes: an exception that crossed back into Rust would abort the process. */
internal inline fun nativeCallback(tag: String, name: String, body: () -> Unit) {
    try {
        body()
    } catch (e: Exception) {
        Logger.w(tag, "The $name callback failed: ${e.javaClass.simpleName}")
    }
}
