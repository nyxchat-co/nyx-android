package com.nyx.nyxchat.data.directory

import com.nyx.nyxchat.data.diag.DiagLog
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.whistle.model.Organization
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import okhttp3.Response
import uniffi.navia_core.DiagCode
import uniffi.navia_core.DiagKey
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** Outcome of a conditional `GET /orgs`. */
sealed interface DirectoryFetch {
    /** A freshly verified document, with the `ETag` to revalidate it with next time. */
    data class Fetched(val document: VerifiedDirectoryDocument, val etag: String?) : DirectoryFetch

    /** The mediator confirmed the cached copy is still current. */
    data object NotModified : DirectoryFetch
}

/**
 * Reads the signed organisation directory from the mediator (`docs/protocols/whistles.md`, "Signed directory").
 *
 * Every request goes through the [DirectoryTransport], which is Tor to the mediator's onion
 * service: neither call, `GET /orgs` nor the `GET /orgs/{id}` made just before a whistle opens,
 * reaches the mediator's clearnet host from the phone's own address, where the mediator would see
 * the organisation next to the address a whistle account is about to connect from. The onion
 * address authenticates the service, so the document's trust is unchanged: the signature is still
 * checked against the key compiled into the app, for the clearnet mediator origin the document is
 * signed for ([MediatorOriginConfig]). No redirect is followed, and a `3xx` is a status these
 * calls do not take.
 *
 * Nothing that fails verification is returned. The mediator is explicitly not trusted here — it
 * serves the bytes, but the trust anchor for them is compiled into the app
 * ([DirectoryTrustAnchors]), the body is size-capped before it is read, and an origin that could
 * not be resolved at all degrades to "unavailable" rather than to an exception.
 */
@Singleton
class OrgDirectoryDataSource @Inject constructor(
    private val transport: DirectoryTransport,
    private val verifier: SignedDirectoryVerifier,
    private val originConfig: MediatorOriginConfig,
    private val clock: DirectoryClock,
) {

    /**
     * `GET /orgs`, revalidated with [etag] when there is one.
     *
     * @param minVersion the highest `version` already verified on this device; a verified
     * document older than that is refused as a rollback. A document past its `expires_at` is
     * refused as [AppError.DirectoryExpired].
     */
    suspend fun fetchDirectory(etag: String?, minVersion: Long): Result<DirectoryFetch> {
        val origin = originConfig.origin ?: return originUnavailable()
        val conditional = !etag.isNullOrBlank()
        val headers = if (conditional) mapOf(HEADER_IF_NONE_MATCH to etag!!) else emptyMap()

        return execute(PATH_ORGS, headers, conditional) { response, bytes ->
            if (response.code == HTTP_NOT_MODIFIED) {
                Result.Success(DirectoryFetch.NotModified)
            } else {
                val document = verifier.verify(bytes, origin, minVersion, clock.now())
                Result.Success(DirectoryFetch.Fetched(document, response.header(HEADER_ETAG)))
            }
        }
    }

    /**
     * `GET /orgs/{id}` — the refresh-before-open check (`docs/protocols/whistles.md`, "Signed directory").
     *
     * Deliberately unconditional: the whole point of this call is to learn whether the entry
     * changed since the list was cached, so revalidating it against an `ETag` and being told
     * "not modified" would answer the wrong question. [execute] therefore treats a 304 here as a
     * protocol violation rather than a cache hit.
     *
     * Returns the single entry the signed document carries. A document that verifies but does not
     * contain [orgId] is refused: an organisation that answers a request for one id with another
     * is not something to open a whistle against.
     */
    suspend fun fetchOrganization(orgId: String, minVersion: Long): Result<Organization> {
        if (!ORG_ID_PATTERN.matches(orgId)) {
            return Result.Error(AppError.ValidationError("Organisation id has the wrong shape"))
        }

        val origin = originConfig.origin ?: return originUnavailable()

        return execute("$PATH_ORGS/$orgId", emptyMap(), conditional = false) { _, bytes ->
            val document = verifier.verify(bytes, origin, minVersion, clock.now())
            val organization = document.directory.orgs.singleOrNull()
            when {
                organization == null -> Result.Error(
                    AppError.DirectorySignatureInvalid("Single-entry document does not hold exactly one organisation"),
                )
                organization.id != orgId -> Result.Error(
                    AppError.DirectorySignatureInvalid("Single-entry document is for a different organisation"),
                )
                else -> Result.Success(organization)
            }
        }
    }

    /**
     * Runs [request] and hands a bounded 2xx body to [onBody]; maps everything else onto the two
     * typed failures the whistle UI distinguishes.
     *
     * A transport, size or status failure, a redirect among them, is
     * [AppError.DirectoryUnavailable] and is worth retrying. A document that arrived but did not
     * verify is [AppError.DirectorySignatureInvalid] and is not — retrying a forgery just produces
     * the same forgery. A document that verified but has expired is [AppError.DirectoryExpired],
     * which a newer document or a corrected device clock clears.
     *
     * @param conditional whether the request carried `If-None-Match`. A 304 answer to a request
     * that did not ask for one is a mediator that is not following the whistles protocol, and treating it as a
     * cache hit would hand [onBody] an empty body to verify.
     */
    private suspend fun <T> execute(
        path: String,
        headers: Map<String, String>,
        conditional: Boolean,
        onBody: (response: Response, bytes: ByteArray) -> Result<T>,
    ): Result<T> = try {
        transport.get(path, headers) { response ->
            when {
                response.code == HTTP_NOT_MODIFIED && conditional -> onBody(response, EMPTY_BODY)

                response.code == HTTP_NOT_MODIFIED -> Result.Error(
                    AppError.DirectoryUnavailable("Directory answered 304 to an unconditional request"),
                )

                response.isSuccessful -> {
                    val bytes = readBounded(response)
                    if (bytes == null) {
                        Logger.w(TAG, "Directory response exceeded the $MAX_BODY_BYTES byte cap")
                        Result.Error(AppError.DirectoryUnavailable("Directory response is too large"))
                    } else {
                        onBody(response, bytes)
                    }
                }

                response.code == HTTP_NOT_FOUND -> Result.Error(
                    AppError.DirectoryUnavailable("Directory entry does not exist"),
                )

                else -> {
                    DiagLog.event(DiagCode.DIRECTORY_FAIL, DiagKey.STATUS to response.code)
                    Result.Error(AppError.DirectoryUnavailable("Directory request failed with status ${response.code}"))
                }
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: DirectoryExpiredException) {
        Logger.w(TAG, "The organisation directory has expired")
        Result.Error(AppError.DirectoryExpired())
    } catch (e: DirectoryRejectedException) {
        // Deliberately loud: a document that fails verification is either a broken publish or
        // an attempt to steer a source at a DID we do not trust. The message is our own text,
        // never anything the document supplied.
        Logger.security(TAG, "Rejected an organisation directory document: ${e.message}")
        Result.Error(AppError.DirectorySignatureInvalid(e.message ?: "Directory did not verify"))
    } catch (e: IOException) {
        Logger.w(TAG, "Directory request failed: ${Logger.describeThrowable(e)}")
        DiagLog.event(DiagCode.DIRECTORY_FAIL, DiagKey.STATUS to 0)
        Result.Error(AppError.DirectoryUnavailable("Could not reach the organisation directory", e))
    }

    /**
     * The body, or null when it is larger than [MAX_BODY_BYTES].
     *
     * Checked twice on purpose. `Content-Length` is the cheap answer and is what an honest
     * mediator sends, but it is also attacker-controlled and absent on a chunked response — so the
     * read itself is bounded as well, and never pulls more than one byte past the cap into memory.
     * Without this a hostile or misconfigured host could answer the directory request with an
     * endless stream and take the process down with an OOM.
     */
    private fun readBounded(response: Response): ByteArray? {
        if (response.body.contentLength() > MAX_BODY_BYTES) return null

        val source = response.body.source()
        source.request(MAX_BODY_BYTES + 1L)
        if (source.buffer.size > MAX_BODY_BYTES) return null

        return source.readByteArray()
    }

    private fun <T> originUnavailable(): Result<T> = Result.Error(
        AppError.DirectoryUnavailable("Mediator origin is not configured"),
    )

    private companion object {
        const val TAG = "OrgDirectory"
        const val PATH_ORGS = "/orgs"
        const val HEADER_IF_NONE_MATCH = "If-None-Match"
        const val HEADER_ETAG = "ETag"
        const val HTTP_NOT_MODIFIED = 304
        const val HTTP_NOT_FOUND = 404

        /**
         * 2 MiB. The real document is a few KiB per organisation; this is roughly a thousand
         * entries, which is far past anything the directory is expected to hold.
         */
        const val MAX_BODY_BYTES = 2L * 1024L * 1024L

        val ORG_ID_PATTERN = Regex("^[a-z0-9_]{3,64}$")
        val EMPTY_BODY = ByteArray(0)
    }
}
