package com.nyx.nyxchat.domain.attachment.model

/**
 * What the organisation's gateway reported about fetching an item a source sent
 * (`fetch-status`, `docs/protocols/attachments.md`, "`delivered` and `fetch-status`"). Only whistle threads track it.
 */
enum class PeerFetchState {
    /** No report yet. */
    NONE,

    /** The gateway downloaded and stored the item; the source deletes its blob. */
    FETCHED,

    /** The blob was gone before the gateway fetched it. */
    EXPIRED,

    /** The gateway's download failed verification. */
    CORRUPT,

    /** The gateway did not accept the item. */
    REFUSED,
}
