package com.nyx.nyxchat.desktop.shell

/** Linux gets the freedesktop server when `gdbus` is there; every other system, and a Linux without it, gets the tray icon's message. */
fun systemNotificationSink(os: String, tray: DesktopTray, commands: CommandRunner = SystemCommands): NotificationSink =
    if (!os.startsWith("Mac") && !os.startsWith("Windows") && commands.run("gdbus", "--version") != null) FreedesktopNotificationSink(commands) else tray
