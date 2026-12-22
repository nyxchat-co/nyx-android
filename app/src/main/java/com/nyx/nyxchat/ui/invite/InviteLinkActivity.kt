package com.nyx.nyxchat.ui.invite

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.inapp.InAppNotifier
import com.nyx.nyxchat.ui.share.ShareIntake
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * The entry point of an invite link, `https://<INVITE_HOST>/i#<payload>` (an App Link): decodes
 * it, parks the invite in `PendingInviteStore` and opens the app. It draws nothing and finishes at
 * once.
 *
 * A trampoline for the reason `ShareReceiverActivity` is one: `MainActivity` acts on a plain launch
 * of itself and nothing a sender put in its intent (`LaunchIntents`). The app is brought forward
 * the way a notification tap does it (new task, clear top, single top), and the main screen, which
 * exists only past setup and the PIN, shows an "Add <name>?" confirmation over whatever screen is up.
 * Nothing is sent to the mediator until the user taps Add. Nothing about the link is logged; the
 * logic lives in [InviteLinkIntake].
 */
@AndroidEntryPoint
class InviteLinkActivity : ComponentActivity() {

    @Inject
    lateinit var inviteLinkIntake: InviteLinkIntake

    @Inject
    lateinit var notifier: InAppNotifier

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A recreated activity already handled its intent
        if (savedInstanceState != null) {
            finish()
            return
        }
        val received = intent
        lifecycleScope.launch {
            val outcome = inviteLinkIntake.accept(received)
            // A refusal opens the app too, so the notice is seen
            Logger.d("INVITE_LINK", "Intake outcome=$outcome, bringing the app forward")
            if (outcome == InviteLinkOutcome.Refused) notifier.error(R.string.invite_link_invalid)
            startActivity(ShareIntake.launchOf(this@InviteLinkActivity, null))
            finish()
        }
    }
}
