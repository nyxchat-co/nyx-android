package com.nyx.nyxchat.ui.share

import android.content.Intent
import android.net.Uri
import androidx.core.content.IntentCompat
import com.nyx.nyxchat.domain.attachment.usecase.SendAttachmentsUseCase
import com.nyx.nyxchat.domain.control.VerifyLinkCodec
import com.nyx.nyxchat.domain.share.model.SharedContent

/**
 * Turns the intent of "Share to Nyx" into [SharedContent], or refuses it.
 *
 * Threat model
 * - Asset: the app's private files and whatever the composer would send under the user's name.
 * - Threat actor: any app on the device, which needs no permission to start the share entry
 *   point (exported, as a share target must be), and which controls every byte of the intent.
 * - Attack vector: a share naming a `file://` path, or a `content://` URI into this app's own
 *   providers (the export provider, say), would make the attach pipeline read and then send the
 *   app's private data to a peer the user picks, while the share sheet shows nothing wrong. Extras
 *   that do not unparcel, a list of thousands, or a text of megabytes would crash or stall the
 *   process.
 * - Severity: HIGH (CWE-73 External Control of File Name or Path; OWASP MASVS-PLATFORM-1).
 *
 * Rules: only `content://` URIs with an authority of another package (by name, and by the provider
 * the package manager resolves it to), that this process can read now, no user-id prefix
 * (`content://10@...` names another user's provider), at most [SendAttachmentsUseCase.MAX_ITEMS]
 * of them, from `EXTRA_STREAM`, and the text from `EXTRA_TEXT`, capped. `ClipData`, the subject
 * and every other extra are ignored. The sender's MIME claim only routes an item to the photo
 * path or the document path (see [SharedContent]); the attach pipeline reads the bytes. Nothing
 * here logs a URI or text, and an input with nothing acceptable is null. A text with a contact
 * verification link in it is not accepted (`VerifyLinkCodec.appearsIn`).
 */
object ShareIntentParser {

    /** A shared text longer than this is cut: the composer refuses what it cannot send anyway. */
    internal const val MAX_TEXT_CHARS = 20_000

    /** A URI longer than this is not a provider's. */
    internal const val MAX_URI_CHARS = 2_048

    /**
     * @param ownPackage the app's package: no URI whose authority is it, or one of its sub-authorities
     * @param claimedType the provider's type for a URI, null when it names none or cannot be asked
     * @param canRead whether this process may read the URI now (`checkUriPermission` for read). A
     *   sender can put a URI in `EXTRA_STREAM` that the share grants nothing for; forwarding the
     *   grant of such a URI throws at `startActivity`, and the pipeline could not read it anyway
     * @param isOwnProvider whether the app's own package declares a provider for the authority,
     *   whatever its name: a library's provider is as private as the app's own
     */
    fun parse(
        intent: Intent?,
        ownPackage: String,
        claimedType: (Uri) -> String?,
        canRead: (Uri) -> Boolean = { true },
        isOwnProvider: (String) -> Boolean = { false },
    ): SharedContent? {
        if (intent == null) return null
        val action = intent.action
        if (action != Intent.ACTION_SEND && action != Intent.ACTION_SEND_MULTIPLE) return null

        val streams = streamsOf(intent, action)
            .asSequence()
            // Validated and kept in the form the rest of the app will parse again: on old platforms a
            // parcelled hierarchical Uri can carry an authority that differs from its string
            .map { Uri.parse(it.toString()) }
            .filter { isAcceptable(it, ownPackage) }
            .filter { uri -> guarded(false) { !isOwnProvider(uri.authority.orEmpty()) && canRead(uri) } }
            .distinctBy { it.toString() }
            .take(SendAttachmentsUseCase.MAX_ITEMS)
            .toList()

        val media = mutableListOf<String>()
        val documents = mutableListOf<String>()
        for (uri in streams) {
            val type = try {
                claimedType(uri) ?: intent.type
            } catch (e: RuntimeException) {
                // A provider that throws when asked its type is still a document
                null
            }
            if (isMediaType(type)) media += uri.toString() else documents += uri.toString()
        }

        val text = textOf(intent)
        val content = SharedContent(media = media, documents = documents, text = text)
        return content.takeUnless { it.isEmpty }
    }

    /** Whether [uri] may be read as a shared item: a `content://` URI that is not this app's own. */
    internal fun isAcceptable(uri: Uri, ownPackage: String): Boolean {
        if (!"content".equals(uri.scheme, ignoreCase = true)) return false
        if (uri.toString().length > MAX_URI_CHARS) return false
        val authority = uri.authority?.lowercase().orEmpty()
        if (authority.isEmpty() || '@' in authority) return false
        val own = ownPackage.lowercase()
        return authority != own && !authority.startsWith("$own.")
    }

    /** A check that throws (a provider lookup, a permission query) refuses; [default] is that answer. */
    private inline fun guarded(default: Boolean, check: () -> Boolean): Boolean = try {
        check()
    } catch (e: RuntimeException) {
        default
    }

    private fun streamsOf(intent: Intent, action: String): List<Uri> = try {
        if (action == Intent.ACTION_SEND) {
            listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
        } else {
            // The list's element type is erased: a sender can put anything in it
            IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty().toList<Any?>().filterIsInstance<Uri>()
        }
    } catch (e: RuntimeException) {
        // BadParcelableException and its kind: another app can send a parcel that does not unmarshal
        emptyList()
    }

    private fun textOf(intent: Intent): String? {
        val shared = try {
            intent.getCharSequenceExtra(Intent.EXTRA_TEXT)
        } catch (e: RuntimeException) {
            null
        }
        return shared?.toString()?.take(MAX_TEXT_CHARS)?.takeUnless { it.isBlank() || VerifyLinkCodec.appearsIn(it) }
    }

    private fun isMediaType(type: String?): Boolean {
        val lower = type?.lowercase() ?: return false
        return lower.startsWith("image/") || lower.startsWith("video/")
    }
}
