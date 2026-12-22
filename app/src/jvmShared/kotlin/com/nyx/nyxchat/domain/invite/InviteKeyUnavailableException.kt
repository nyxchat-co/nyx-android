package com.nyx.nyxchat.domain.invite

/**
 * The ML-KEM key of an invite code could not be stored or fetched, or is not the one the code names.
 * Nothing was sent, and there is no classical fallback.
 *
 * @property permanent true when asking again cannot help (the mediator has no `prekey/1`, the key
 *   expired, the answer was not a key, the key's hash is not `kh`): the code is no longer valid.
 *   False for a failure that may pass: no answer, no connection, a limit.
 */
class InviteKeyUnavailableException(val permanent: Boolean) : IllegalStateException("invite key unavailable")
