package com.nyx.nyxchat.data.attachments.transfer

import com.nyx.nyxchat.data.attachments.export.ExportDirectory
import com.nyx.nyxchat.data.attachments.media.VoiceDrafts
import com.nyx.nyxchat.data.attachments.media.VoiceRecorder
import com.nyx.nyxchat.data.attachments.view.AttachmentMemoryCache
import com.nyx.nyxchat.data.attachments.view.AttachmentPlayers
import com.nyx.nyxchat.domain.auth.AppLockCleanup
import dagger.Lazy
import javax.inject.Inject

/**
 * Attachments' part of the app lock (`docs/protocols/attachments.md`, "On the device"): at the lock
 * deadline, in the foreground or the background, every transfer and the preparation are cancelled
 * (a chunk in flight is aborted; what is stored resumes them after the PIN), the jobs are stopped,
 * the in-memory voice-draft keys are dropped, each draft's file with them
 * ([VoiceDrafts.discardAll]), the players are paused and released, the image memory cache is
 * emptied, `cacheDir/export/` is emptied, so no other app reads a copy past the lock, a voice note
 * being recorded is ended and deleted ([VoiceRecorder.discard]), `tmp/` is emptied, and the lock's
 * stale sweep runs for a process whose PIN found the session usable
 * ([TransferManager.cleanUpAfterLock]).
 */
class TransferLockCleanup @Inject constructor(
    private val transferManager: Lazy<TransferManager>,
    private val players: Lazy<AttachmentPlayers>,
    private val imageCache: Lazy<AttachmentMemoryCache>,
    private val voiceDrafts: Lazy<VoiceDrafts>,
    private val voiceRecorder: Lazy<VoiceRecorder>,
    private val exports: Lazy<ExportDirectory>,
) : AppLockCleanup {
    override suspend fun onLocked() {
        val manager = transferManager.get()
        // Before the first suspension, so it happens before the session close
        manager.stopForLock()
        voiceDrafts.get().discardAll()
        players.get().releaseAll()
        imageCache.get().clear()
        exports.get().sweep()
        try {
            // Its microphone stops before its first suspension too, unless a start or a stop holds it
            voiceRecorder.get().discard()
        } finally {
            manager.cleanUpAfterLock()
        }
    }
}
