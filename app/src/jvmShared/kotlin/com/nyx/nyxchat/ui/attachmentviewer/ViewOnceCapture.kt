package com.nyx.nyxchat.ui.attachmentviewer

import javax.inject.Inject
import javax.inject.Singleton

/**
 * Whether the window the viewer is in can keep a view-once item out of every capture. A phone screen always can, with its
 * secure flag; a desktop window says so once the system has taken the exclusion, and a viewer that is told it cannot
 * refuses the item before the one look is taken.
 */
@Singleton
class ViewOnceCapture @Inject constructor() {
    @Volatile
    var excluded: Boolean = true
}
