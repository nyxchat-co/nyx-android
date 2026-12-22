package com.nyx.nyxchat.ui.notification

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import com.nyx.nyxchat.domain.reminder.PendingNoteRequestStore
import com.nyx.nyxchat.ui.share.ShareIntake
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Where a tap on a note's reminder lands. Not exported: only the reminder's own `PendingIntent`
 * reaches it, so no other app can name a note to open (the exported `MainActivity` takes no such
 * route). It parks the note's id in [PendingNoteRequestStore], starts `MainActivity` as a plain
 * launch (the PIN first when locked) and finishes at once; the main screen claims the request after
 * the PIN and opens the chat the way the chat list does, so a hidden Note to self still asks for
 * its secret code. A tap after the process died starts this activity in the new process, so the
 * request is parked there. It logs nothing.
 */
@AndroidEntryPoint
class NoteReminderActivity : ComponentActivity() {
    @Inject
    lateinit var requests: PendingNoteRequestStore

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            noteOf(intent?.data)?.let(requests::offer)
            startActivity(ShareIntake.launchOf(this, null))
        }
        finish()
    }

    internal companion object {
        const val SCHEME = "nyx-note"

        fun noteOf(data: Uri?): String? = data?.takeIf { it.scheme == SCHEME }?.schemeSpecificPart?.takeIf { it.isNotBlank() }
    }
}
