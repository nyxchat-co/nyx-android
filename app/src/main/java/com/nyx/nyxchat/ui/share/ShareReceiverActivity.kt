package com.nyx.nyxchat.ui.share

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Process
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.inapp.InAppNotifier
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * The entry point of "Share to Nyx" (`docs/protocols/attachments.md`, "On the device"): validates what another app shared,
 * parks it in [PendingShareStore] and opens the app. It draws nothing and finishes at once.
 *
 * Why a trampoline and not intent filters on `MainActivity`
 * - `MainActivity` acts on a plain launch of itself and nothing a sender put in its intent
 *   (`LaunchIntents`): that rule is what keeps a crafted intent from reaching the screens behind
 *   the PIN. Share filters there would make the intent it distrusts a feature, and the check of
 *   what a share may hold would sit beside the app's most sensitive entry.
 * - `MainActivity` is a standard-mode activity: a share would start a second instance in the
 *   sender's task. Here the share is parsed in a component of its own and `MainActivity` is
 *   brought forward the way a notification tap does (`NotificationIntents`: new task, clear top,
 *   single top), so there is one instance, `onNewIntent` when it runs.
 *
 * How the share survives the PIN: the validated content waits in the in-memory store, and the
 * main screen, which exists only past the PIN, opens the picker when it composes. A locked app
 * therefore shows the PIN first, and the picker follows it.
 *
 * Read access: the grant of the share intent belongs to this activity, which ends in a moment.
 * It is handed on to `MainActivity` with the `ClipData` of the URIs and
 * [Intent.FLAG_GRANT_READ_URI_PERMISSION], so it lasts as long as that activity does and the
 * chosen chat's attach pipeline can read the items. `MainActivity` ignores the clip itself. A
 * provider that offers no lasting grant holds for this process only, as for any pick.
 *
 * A share from a device that has not finished setup is dropped: the app opens on its first screen.
 * A URI the share did not grant (named in the extras alone) is dropped by the parser, and a grant
 * that still cannot be handed on drops the items and opens the app plainly. The share is never
 * placed by popping the back stack: the picker opens on top of wherever the user is, once past the
 * PIN (`MainNavigation`). Nothing about a share is logged or persisted; the logic lives in
 * [ShareIntake].
 */
@AndroidEntryPoint
class ShareReceiverActivity : ComponentActivity() {

    @Inject
    lateinit var shareIntake: ShareIntake

    @Inject
    lateinit var notifier: InAppNotifier

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A recreated activity (a configuration change, a lock landing mid-intake) handles its intent again: the first
        // instance's work was cancelled with it, and an offer replaces whatever waited, so nothing doubles
        val received = intent
        // Only the share's own task, never one a sender started us in (ShareIntake.launchOf)
        val inShareTask = isTaskRoot
        lifecycleScope.launch {
            val outcome = shareIntake.accept(
                received = received,
                ownPackage = packageName,
                claimedType = { uri -> contentResolver.getType(uri) },
                // Only what the share actually granted: a URI named in the extras alone is not ours to read
                canRead = { uri ->
                    checkUriPermission(uri, Process.myPid(), Process.myUid(), Intent.FLAG_GRANT_READ_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED
                },
                isOwnProvider = { authority -> packageManager.resolveContentProvider(authority, 0)?.packageName == packageName },
            )
            if (outcome == ShareOutcome.Refused) {
                // The app opens too, so the notice is seen
                notifier.error(R.string.share_error_cannot_share)
                startActivity(ShareIntake.launchOf(this@ShareReceiverActivity, null, inShareTask))
                finish()
                return@launch
            }
            val content = (outcome as? ShareOutcome.Accepted)?.content
            try {
                startActivity(ShareIntake.launchOf(this@ShareReceiverActivity, content, inShareTask))
            } catch (e: SecurityException) {
                // The grant could not be handed on: open the app with the items dropped
                shareIntake.drop()
                startActivity(ShareIntake.launchOf(this@ShareReceiverActivity, null, inShareTask))
            }
            finish()
        }
    }
}
