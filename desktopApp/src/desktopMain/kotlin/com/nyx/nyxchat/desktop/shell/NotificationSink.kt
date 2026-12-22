package com.nyx.nyxchat.desktop.shell

/** Where a notification's fixed text ends up: the operating system's notification surface. [show] with an id already showing replaces it where the surface can. */
interface NotificationSink {
    fun show(id: Int, text: String)

    fun cancel(id: Int)
}
