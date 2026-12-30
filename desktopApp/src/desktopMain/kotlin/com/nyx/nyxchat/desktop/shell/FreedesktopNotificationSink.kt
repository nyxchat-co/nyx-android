package com.nyx.nyxchat.desktop.shell

/**
 * [NotificationSink] on `org.freedesktop.Notifications`, which every Linux desktop that shows notifications serves, through
 * `gdbus` from GLib: no library and no daemon of ours. The server returns an id per notification; showing again under the
 * same id of ours replaces it.
 */
class FreedesktopNotificationSink(private val commands: CommandRunner = SystemCommands) : NotificationSink {
    private val serverIds = HashMap<Int, Int>()

    override fun show(id: Int, text: String) {
        val replaces = synchronized(serverIds) { serverIds[id] ?: 0 }
        val reply = commands.run(*notify(replaces, text)) ?: return
        val assigned = REPLY_ID.find(reply)?.groupValues?.get(1)?.toIntOrNull() ?: return
        synchronized(serverIds) { serverIds[id] = assigned }
    }

    override fun cancel(id: Int) {
        val serverId = synchronized(serverIds) { serverIds.remove(id) } ?: return
        commands.run(*call("CloseNotification", "uint32 $serverId"))
    }

    internal companion object {
        private val REPLY_ID = Regex("""\(uint32 ([0-9]+),\)""")

        fun notify(replaces: Int, text: String): Array<String> = call(
            "Notify",
            quoted("Nyx"),
            "uint32 $replaces",
            quoted(""),
            quoted("Nyx"),
            quoted(text),
            "[]",
            "{}",
            "int32 -1",
        )

        private fun call(method: String, vararg args: String): Array<String> = arrayOf(
            "gdbus", "call", "--session",
            "--dest", "org.freedesktop.Notifications",
            "--object-path", "/org/freedesktop/Notifications",
            "--method", "org.freedesktop.Notifications.$method",
            *args,
        )

        private fun quoted(text: String): String = "'" + text.replace("\\", "\\\\").replace("'", "\\'") + "'"
    }
}
