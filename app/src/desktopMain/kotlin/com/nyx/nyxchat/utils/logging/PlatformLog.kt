package com.nyx.nyxchat.utils.logging

internal object PlatformLog {
    fun v(tag: String, message: String, throwable: Throwable? = null) = print("V", tag, message, throwable)

    fun d(tag: String, message: String, throwable: Throwable? = null) = print("D", tag, message, throwable)

    fun i(tag: String, message: String, throwable: Throwable? = null) = print("I", tag, message, throwable)

    fun w(tag: String, message: String, throwable: Throwable? = null) = print("W", tag, message, throwable)

    fun e(tag: String, message: String, throwable: Throwable? = null) = print("E", tag, message, throwable)

    private fun print(level: String, tag: String, message: String, throwable: Throwable?) {
        System.err.println("$level/$tag: $message")
        throwable?.printStackTrace()
    }
}
