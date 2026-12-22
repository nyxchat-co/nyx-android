package com.nyx.nyxchat.architecture

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The classes split across files (`WebSocketManager`, `MessageRepositoryImpl`, `GroupRepositoryImpl`,
 * `InviteRepositoryImpl`, `WhistleRepositoryImpl`) and the parts `ChatViewModel` hands its work to
 * are one module's worth of `internal`, so every member another file reads is visible to the whole
 * app. `PendingWhistleStore` holds its locks the same way. These members guard an invariant (a lock,
 * a send queue, a job that is replaced) and are only touched by the class itself, so they stay
 * `private`; the other files go through `ConnectionEvents.forceReconnect`, `withRosterLock` and the like.
 */
class SplitStateStaysPrivateTest {

    @Test
    fun `lock-guarded and in-memory state of the split classes is private`() {
        val notPrivate = GUARDED.flatMap { (path, names) ->
            val source = LayerSources.blankComments(LayerSources.file(path).readText())
            names
                .filterNot { name -> Regex("""^\s*private (?:suspend )?(?:val|var|fun) $name\b""", RegexOption.MULTILINE).containsMatchIn(source) }
                .map { name -> "$path: $name" }
        }

        assertTrue("not private any more:\n" + notPrivate.joinToString("\n"), notPrivate.isEmpty())
    }

    private companion object {
        val GUARDED = listOf(
            "data/websocket/WebSocketManager.kt" to listOf("stateLock", "connectionGeneration", "connectionAuth", "forceReconnectLocked"),
            "data/websocket/DefaultNetworkTracker.kt" to listOf("redialJob", "defaultHandle", "socketHandle", "lost", "blocked"),
            "data/repository/MessageRepositoryImpl.kt" to listOf("firstSends", "heldOffline"),
            "data/repository/GroupRepositoryImpl.kt" to listOf("rosterLock"),
            "data/repository/InviteRepositoryImpl.kt" to listOf("acceptMutex", "indexMutex", "unconfirmedAcceptSignals"),
            "data/repository/WhistleRepositoryImpl.kt" to listOf("linkUpMutex", "busyChanges"),
            "data/repository/PendingWhistleStore.kt" to listOf("pendingIndexMutex", "pendingRecordMutex"),
            "ui/chat/ChatVoice.kt" to listOf("voiceDraft", "voiceMutex", "ownsVoiceRecording", "isCleared", "voiceHoldHintJob"),
            "ui/chat/ChatAttachments.kt" to listOf("whistleSend", "whistleSendJob"),
            "ui/chat/InChatSearch.kt" to listOf("searchJob"),
        )
    }
}
