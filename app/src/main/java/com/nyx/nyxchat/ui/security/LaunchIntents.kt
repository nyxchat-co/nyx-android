package com.nyx.nyxchat.ui.security

import android.app.Activity
import android.content.Intent

/**
 * The intent an exported activity acts on: a plain launch of itself, whatever intent it was
 * started with.
 *
 * Threat model
 * - Asset: the screens behind the PIN (the chat list, a conversation, a whistle) and whatever they
 *   load on the way in.
 * - Threat actor: any app on the device, which needs no permission to start `MainActivity`
 *   (exported, as a launcher activity is), and anyone holding the handset with `adb`.
 * - Attack vector: when the NavHost sets its graph on an empty back stack (a cold start, a new
 *   process, a new activity instance), Navigation reads the hosting activity's intent and follows
 *   the deep link it finds there: the `android-support-nav:controller:deepLinkIds` extra, with its
 *   arguments and extras. It checks only that the ids name destinations of the graph, and those are
 *   fixed: a destination's id is the hash of its route. Followed, the deep link opens the chat list
 *   or a given conversation on top of the login screen, with no PIN asked. The app lock cannot
 *   see it: nothing was backgrounded, and nothing was authenticated.
 * - Severity: HIGH (OWASP MASVS-AUTH-2, MASVS-PLATFORM-1; CWE-288 Authentication Bypass Using an
 *   Alternate Path or Channel; CWE-926 Improper Export of Android Application Components).
 *
 * [sanitized] builds a new explicit intent for the activity's own class, with no action, data,
 * flags or extras, so nothing a sender put in its intent reaches Navigation or the `SavedStateHandle`
 * defaults of an activity-scoped ViewModel. The app declares no deep links, so no URI is one of its
 * own. Only the string extras a caller names are carried over, read as strings. When the extras
 * cannot be read (another app can send a parcel that does not unmarshal), none are.
 */
internal object LaunchIntents {

    /**
     * A launch of [activity]'s own class that carries [intent]'s string extras named in
     * [keptStringExtras] and nothing else of it. What `onCreate` hands to `setIntent` before
     * anything reads the intent.
     */
    fun sanitized(activity: Activity, intent: Intent?, keptStringExtras: Collection<String> = emptyList()): Intent {
        val launch = Intent(activity, activity.javaClass)
        if (intent == null || keptStringExtras.isEmpty()) return launch

        val kept = try {
            keptStringExtras.mapNotNull { key -> intent.getStringExtra(key)?.let { key to it } }
        } catch (e: RuntimeException) {
            // BadParcelableException and its kind, from extras that do not unmarshal.
            return launch
        }
        kept.forEach { (key, value) -> launch.putExtra(key, value) }
        return launch
    }
}
