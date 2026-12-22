package com.nyx.nyxchat.ui.share

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.onboarding.usecase.IsSetupCompleteUseCase
import com.nyx.nyxchat.domain.share.PendingShareStore
import com.nyx.nyxchat.domain.share.model.SharedContent
import com.nyx.nyxchat.ui.MainActivity
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** What [ShareIntake.accept] made of a share. */
sealed interface ShareOutcome {
    /** Nothing usable in it: say "Can't share this". */
    data object Refused : ShareOutcome

    /** Fine, but this device has not finished setup: the app opens on its first screen. */
    data object NotSetUp : ShareOutcome

    /** Parked in the store, to be placed by the picker. */
    data class Accepted(val content: SharedContent) : ShareOutcome
}

/**
 * The logic of `ShareReceiverActivity`, apart from the activity so it can be tested: validates the
 * intent, checks that setup is finished, parks the share, and builds the launch of `MainActivity`.
 *
 * The setup check reads the stored flag only (`isSetupComplete`). This entry point is exported and
 * runs before anything else of the app has, so it must not initialise the master key or touch
 * anything a plain launch would not.
 */
class ShareIntake @Inject constructor(
    private val store: PendingShareStore,
    private val isSetupComplete: IsSetupCompleteUseCase,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) {
    suspend fun accept(
        received: Intent?,
        ownPackage: String,
        claimedType: (Uri) -> String?,
        canRead: (Uri) -> Boolean,
        isOwnProvider: (String) -> Boolean,
    ): ShareOutcome = withContext(ioDispatcher) {
        val content = ShareIntentParser.parse(received, ownPackage, claimedType, canRead, isOwnProvider)
            ?: return@withContext ShareOutcome.Refused
        val setUp = try {
            isSetupComplete()
        } catch (e: RuntimeException) {
            false
        }
        if (!setUp) return@withContext ShareOutcome.NotSetUp
        store.offer(content)
        ShareOutcome.Accepted(content)
    }

    /** The share could not be handed on: it is dropped, and the app opens as for a plain launch. */
    fun drop() = store.cancel()

    companion object {
        /**
         * The launch of `MainActivity`, the way a notification tap does it (new task, clear top,
         * single top). With [content], its URIs travel as the `ClipData` with a read grant only: the
         * grant the share gave this short-lived activity is handed on, so it lasts as long as
         * `MainActivity`. No write, persistable or prefix grant; a share of text alone carries no
         * clip and no grant.
         *
         * With [inShareTask] the new task flag is left out, so `MainActivity` opens in the task the
         * share arrived in and Back ends in the sender's app. Pass it only when the receiving
         * activity is the root of its task (`isTaskRoot`): with its empty `taskAffinity`, that is a
         * task of its own that no other app's activity sits in. The flags of the share intent cannot
         * tell: a sender sets them, and `MULTIPLE_TASK` or `NEW_DOCUMENT` without a new task leaves
         * the receiver in the sender's task, where `MainActivity` would open under whatever the
         * sender puts on top of it, a copy of the PIN pad say. Any other share opens `MainActivity`
         * in the app's own task.
         *
         * Some vendor shells show a share started as a task of its own in a floating window and bring
         * the chooser back when it ends, so a `MainActivity` pushed into the app's task would leave
         * that window empty and the share unfinished (`docs/protocols/attachments.md`, "On the
         * device"); that is why it opens inside the share's task when it can.
         */
        fun launchOf(context: Context, content: SharedContent?, inShareTask: Boolean = false): Intent {
            val launch = Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            if (!inShareTask) launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val uris = content?.let { it.media + it.documents }.orEmpty().map(Uri::parse)
            if (uris.isNotEmpty()) {
                val clip = ClipData.newRawUri("", uris.first())
                uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
                launch.clipData = clip
                launch.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            return launch
        }
    }
}
