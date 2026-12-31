package com.nyx.nyxchat.desktop

import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.inapp.InAppNotifier
import java.io.File

private const val CAPTURE_MARKER = "capture-notice-shown"
private const val UNBOUND_MARKER = "vault-unbound-notice-shown"

/** Says once, and never again for the data in [root], what this computer cannot do for the app. */
internal class LimitNotices(private val root: File, private val notifier: InAppNotifier) {

    fun show(capturesBlocked: Boolean, vaultBound: Boolean) {
        if (!capturesBlocked) once(CAPTURE_MARKER) { notifier.info(R.string.desktop_capture_not_blocked) }
        if (!vaultBound) once(UNBOUND_MARKER) { notifier.error(R.string.desktop_vault_not_device_bound) }
    }

    private fun once(marker: String, tell: () -> Unit) {
        val told = File(root, marker)
        if (told.exists()) return
        tell()
        told.createNewFile()
    }
}
