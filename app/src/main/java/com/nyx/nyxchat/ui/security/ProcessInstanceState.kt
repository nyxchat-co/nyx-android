package com.nyx.nyxchat.ui.security

import android.os.Bundle
import java.util.UUID

/**
 * Lets an activity restore the instance state that this process saved, and no other.
 *
 * Threat model
 * - Asset: the screen behind the PIN that the user last had open (a conversation, a whistle, the
 *   contact list) and whatever it loads on the way back.
 * - Threat actor: anyone who picks up the handset after the system has killed the app in the
 *   background, under memory pressure or for a permission change, however short the lock timeout.
 * - Attack vector: Android keeps an activity's saved instance state when it kills a backgrounded
 *   process, and hands that state to the activity it creates in a new process when the user comes
 *   back from the recents screen. `MainActivity`'s state carries the navigation back stack, which
 *   `rememberNavController` saves. Restored as it is, it reopens the conversation the old process
 *   showed and loads its messages in a process that has not asked for the PIN. The app lock
 *   cannot see this: its background clock died with the old process.
 * - Severity: HIGH (OWASP MASVS-AUTH-2; CWE-288 Authentication Bypass Using an Alternate Path or
 *   Channel).
 *
 * [stamp] marks the state the activity saves with a random token that this process mints when the
 * class is first used and keeps in memory only. [restorable] hands a saved state back only when it
 * carries that token. State that an earlier process saved, or that carries no token, never reaches
 * `super.onCreate`, so the activity starts with nothing restored: an empty back stack, no
 * `rememberSaveable` value, no `SavedStateHandle` content. The app then opens on the start
 * destination `NavigationViewModel` picks, the PIN for a set-up install. On an empty back stack
 * Navigation would follow a deep link in the activity's intent instead, so `MainActivity` cleans
 * its intent first ([LaunchIntents]). A setup that was not finished starts again at welcome,
 * which matches its answers: they are held in memory only, so they died with the old process too.
 *
 * A recreation inside the process (a rotation, a theme change) keeps its state. The app lock
 * covers that process, and whatever behind the PIN its back stack holds, the user reached through
 * the PIN in that same process.
 */
internal class ProcessInstanceState(private val token: String) {

    /** Marks [outState] as saved by this process. Called from `onSaveInstanceState`. */
    fun stamp(outState: Bundle) {
        outState.putString(KEY_TOKEN, token)
    }

    /**
     * [savedInstanceState] when this process saved it, null otherwise. What `onCreate` hands to
     * `super.onCreate`.
     */
    fun restorable(savedInstanceState: Bundle?): Bundle? = savedInstanceState?.takeIf { it.getString(KEY_TOKEN) == token }

    companion object {
        private const val KEY_TOKEN = "nyx:instance_state_process_token"

        /** This process's instance: one token per process, minted when the class is first used. */
        val current = ProcessInstanceState(UUID.randomUUID().toString())
    }
}
