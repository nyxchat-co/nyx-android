package com.nyx.nyxchat.ui.notification

import android.os.Bundle
import androidx.activity.ComponentActivity
import com.nyx.nyxchat.domain.backup.PendingBackupRequestStore
import com.nyx.nyxchat.ui.share.ShareIntake
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Where a tap on the backup reminder lands. Not exported: only the reminder's own `PendingIntent`
 * reaches it, so no other app can ask the app for Create backup (the exported `MainActivity` takes
 * no such route). It parks a one-shot request in [PendingBackupRequestStore], starts `MainActivity`
 * as a plain launch (the PIN first when locked) and finishes at once; the main screen claims the
 * request after the PIN. A tap after the process died starts this activity in the new process, so
 * the request is parked there. It carries and logs nothing.
 */
@AndroidEntryPoint
class BackupReminderActivity : ComponentActivity() {
    @Inject
    lateinit var requests: PendingBackupRequestStore

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            requests.offer()
            startActivity(ShareIntake.launchOf(this, null))
        }
        finish()
    }
}
