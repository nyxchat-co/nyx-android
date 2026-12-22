package com.nyx.nyxchat.ui.platform

enum class AppPermission { Microphone, Camera, Notifications }

/** What a permission request came back with; [canAskAgain] is false once the system will no longer show its dialog for one it refused. */
class PermissionOutcome(val granted: Map<AppPermission, Boolean>, val canAskAgain: Boolean)
