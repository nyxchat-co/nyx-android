package com.nyx.nyxchat.constants

/**
 * Central constants for the application
 */
object AppConstants {
    /**
     * Security-related constants
     */
    object Security {
        /** Length of the PIN, which is always digits. */
        const val PIN_LENGTH = 6

        const val MAX_PIN_ATTEMPTS = 5

        /**
         * How long the app may sit in the background before it re-locks and sends the user
         * back to the PIN screen.
         *
         * 60 seconds is short enough that a phone left on a table, handed over at a border,
         * or grabbed while unattended does not stay unlocked, and long enough that the
         * normal "switch to the camera, copy a code, come back" round trip is not punished.
         *
         * Settings now exposes this as a user-selectable value — 30 s / 1 min / 5 min / 15 min,
         * enumerated by `domain/security/AppLockTimeout`. This constant remains the default
         * applied until the user picks a rung, which is why `AppLockPolicy.shouldLock` takes
         * the timeout as a parameter rather than reading the constant directly, and why
         * `AppLockTimeout.DEFAULT` is derived from this value.
         */
        const val APP_LOCK_TIMEOUT_MS = 60_000L

        /**
         * The longest the app lock's deadline timer waits before it reads the clock again.
         *
         * The timer waits with `delay`, which counts on a clock that stops while the device is in
         * deep sleep, and the deadline is on `SystemClock.elapsedRealtime`, which does not. A
         * timer that waited out the whole timeout at once would therefore lock late by however
         * long the device slept. Waiting in steps of at most this long means the lock lands
         * within this much of awake time after the device wakes past the deadline. Two deadline
         * checks cover that gap: `AppLockObserver.onStart` when the app comes to the foreground,
         * and the mediator socket's `LockDeadlineCheck`, which locks before a dial attempt packs
         * its AUTH frame and before an inbound frame is unpacked.
         */
        const val APP_LOCK_DEADLINE_RECHECK_MS = 5_000L

        // PIN lockout durations in milliseconds
        object LockoutDurations {
            const val FIRST_LOCKOUT_MS = 60_000L // 1 minute
            const val SECOND_LOCKOUT_MS = 300_000L // 5 minutes
            const val THIRD_LOCKOUT_MS = 1_800_000L // 30 minutes
            const val FOURTH_LOCKOUT_MS = 3_600_000L // 1 hour
            const val FINAL_LOCKOUT_MS = 86_400_000L // 24 hours
        }

        // Root detection confidence thresholds
        object RootDetectionConfidence {
            const val SINGLE_METHOD = 0.3f
            const val TWO_METHODS = 0.6f
            const val THREE_METHODS = 0.8f
            const val MULTIPLE_METHODS = 0.95f
            const val LOW = SINGLE_METHOD
            const val MEDIUM = TWO_METHODS
            const val HIGH = THREE_METHODS
            const val VERY_HIGH = MULTIPLE_METHODS
        }

        // Risk assessment thresholds
        object RiskLevel {
            const val HIGH_THRESHOLD = 3
            const val MEDIUM_THRESHOLD = 2
            const val LOW_THRESHOLD = 1
        }
    }

    /**
     * Network-related constants
     */
    object Network {
        const val CONNECT_TIMEOUT_SECONDS = 30L
        const val READ_TIMEOUT_SECONDS = 30L
        const val WRITE_TIMEOUT_SECONDS = 30L

        // Certificate pinning
        const val MAX_CERTIFICATE_PINS = 2
        const val CERTIFICATE_PIN_LENGTH = 51
    }

    /**
     * DIDComm mediator protocol constants.
     */
    object Mediator {
        /**
         * How long to wait for the mediator to ACK the connection AUTH before dropping the socket.
         * Every per-DID advertise is an AUTH message too and waits the same 30 s.
         *
         * Deliberately longer than the 10 s the mediator contract gives other ACKs
         * (docs/protocols/whistles.md, "Transport: one socket over Tor per whistle"): the server only flushes the AUTH ACK once its
         * Redis consumer is ready, and a cold Redis can take well over ten seconds. Timing out
         * early here means dropping a socket that was about to work, then backing off.
         */
        const val AUTH_ACK_TIMEOUT_MS = 30_000L

        /**
         * How long a new socket waits for the mediator's hello, the first frame it sends, before it
         * gives the connection up and redials. The hello carries the challenge the AUTH echoes, so
         * without it there is no AUTH to send. The mediator writes it before it reads anything, so
         * it arrives with the first round trip; 10 s is the budget the contract gives every answer
         * other than the AUTH's ([SEND_CONFIRM_TIMEOUT_MS]).
         */
        const val HELLO_TIMEOUT_MS = 10_000L

        /**
         * How long a control request waits for the mediator's answer, its ACK, content reply or
         * NACK, before `MediatorControlClient.request` reports it timed out.
         *
         * 10 s is what the mediator contract gives every ACK other than the AUTH's
         * (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle"). It is shorter than the mediator's 20 s handler budget and its
         * 30 s claim on a request id, so a slow request that succeeds can still be reported as
         * timed out; a caller that sends again with a fresh id has to tolerate the request being
         * handled twice. An answer that arrives after the wait matches nothing and is dropped.
         */
        const val CONTROL_REPLY_TIMEOUT_MS = 10_000L

        /**
         * The most copies of a group message that are packed and written together: a group send goes
         * to its recipients in chunks of this many.
         */
        const val FAN_OUT_CHUNK_SIZE = 8

        /**
         * The longest `retry_after_s` of a `rate_limited` NACK that a send waits out. A longer one
         * (the mediator answers a full recipient queue and a spent daily quota with an hour) is not
         * waited out, since the wait holds the conversation's send queue and a group's later
         * chunks; the send ends `FAILED` at once and the outbox sends it again.
         */
        const val RATE_LIMIT_HOLD_MAX_SECONDS = 60L

        /**
         * How long after an `update_required` answer (a NACK of a forward, or a session whose
         * `min_client` is above this build) the next send goes to the mediator anyway, as a probe.
         * The mediator re-reads `min_client` about every 30 s, so a build it takes again is
         * accepted by then; a probe it still refuses is NACKed again and holds the sends for
         * another interval. Without it, a send held for the update would never reach the mediator to
         * learn that the update is no longer asked for.
         */
        const val UPDATE_REQUIRED_PROBE_INTERVAL_MS = 30_000L

        /**
         * How often an authenticated connection that holds the update-required state sends a tiny
         * forward of its own, to learn that the mediator takes the build again. The composer is
         * disabled meanwhile, so no send would probe; the mediator checks `min_client` on every
         * forward against the value it re-reads about every 30 s, so a lowered value frees the
         * held sends within about a minute, with no reconnect.
         */
        const val UPDATE_REQUIRED_RELEASE_PROBE_INTERVAL_MS = 30_000L

        /** The wait for a `rate_limited` NACK that names no `retry_after_s`. */
        const val RATE_LIMIT_HOLD_DEFAULT_SECONDS = 30L

        /**
         * How many times one send waits out a `rate_limited` NACK and tries again before it ends
         * `FAILED`. A send in a chat holds that chat's send queue meanwhile, which keeps the
         * messages in the order they were written.
         */
        const val RATE_LIMIT_MAX_HOLDS = 2

        /**
         * How long the mediator keeps a DID's advertised attributes after their last refresh
         * (`docs/protocols/push.md`, "Advertise attributes and hints"). A PENDING DIRECT DID that aged
         * out of the invite TTL gets its closing advertise from each re-advertise pass until this
         * long after; past that, nothing on the mediator still wakes it.
         */
        const val ATTRIBUTE_PURGE_MS = 30L * 24 * 60 * 60 * 1_000 // 30 days

        /**
         * How long a socket that stays authenticated waits before it re-advertises every receive
         * DID again. The mediator ends a DID's binding 90 days after its last advertise
         * (the mediator `binding_expiry`), so a socket that outlives that would stop receiving
         * with nothing on the wire to say so; a pass a day keeps the binding far inside it, as the
         * organisation gateway's own pass does. [READVERTISE_JITTER_MS] is added at random.
         */
        const val READVERTISE_INTERVAL_MS = 24L * 60 * 60 * 1_000

        /** The most a daily re-advertise is put off by, drawn at random, so devices do not align. */
        const val READVERTISE_JITTER_MS = 60L * 60 * 1_000

        /**
         * How long one dial of the main socket over Tor waits for the client to be ready before it
         * gives the attempt up and tries again after its backoff, with Tor asked to start again.
         * Nothing falls back to the clearnet meanwhile.
         */
        const val ONION_TOR_WAIT_MS = 30_000L

        /**
         * The WebSocket ping of the main socket over Tor, which is also how long a pong may take. A
         * weak onion circuit can need more than the 20 s of the whistle and wake sockets; the
         * mediator drops a socket silent for 50 s.
         */
        const val ONION_PING_INTERVAL_S = 30L

        /** How many dials of the main socket over Tor may end without authenticating before the next one takes a circuit of its own. */
        const val ONION_DIALS_PER_CIRCUIT = 2

        /**
         * How long the open of the main socket over Tor may take, from the SOCKS connect to the
         * answer of the upgrade. The socket has no read timeout, so without this an upgrade that is
         * never answered waits for ever, and no other dial is made meanwhile. Past the 60 s a
         * connect to an onion service is given.
         */
        const val ONION_OPEN_TIMEOUT_MS = 90_000L

        /**
         * How much waiting over Tor the chats say nothing about. A redial over an onion service takes
         * several seconds on a good network and much longer on a weak one, so a drop is not news.
         * [ONION_FIRST_QUIET_MS] instead until the first connection over Tor of a session, which
         * includes the start of Tor itself.
         */
        const val ONION_QUIET_MS = 20_000L
        const val ONION_FIRST_QUIET_MS = 30_000L

        /**
         * How much waiting over Tor before the chats say that Tor is taking longer than usual and
         * offer the Tor settings. It is also the most waiting that is remembered, so a long outage
         * stops counting after that long connected.
         */
        const val ONION_STALLED_MS = 90_000L

        /**
         * How long Tor may go without connecting, since the main socket last authenticated, before the
         * Standard level is offered: [ONION_OFFER_ROUND_FAILED_MS] once a full round of routes has
         * failed, [ONION_OFFER_MS] otherwise. Counted apart from the debt above, which stops at
         * [ONION_STALLED_MS].
         */
        const val ONION_OFFER_ROUND_FAILED_MS = 180_000L
        const val ONION_OFFER_MS = 300_000L

        /** After this many "Keep waiting" in one process the offer of Standard is not made again. */
        const val ONION_OFFER_KEEPS = 2

        /** How long after the chat list last showed the way back from Standard it shows it again. */
        const val STANDARD_RETURN_AGAIN_MS = 24 * 60 * 60_000L
    }

    /**
     * WebSocket send-path constants.
     */
    object WebSocket {
        /**
         * How long a user-driven send (opening a whistle, closing one, a chat message) waits for an
         * authenticated socket before it fails.
         *
         * A dropped socket usually re-authenticates within about half a second, and a send that
         * lands in that window would fail on the spot: a whistle open showed "No connection"
         * and a chat message went FAILED although the socket was back a moment later. Waiting
         * covers that gap.
         *
         * 10 s, a third of [Mediator.AUTH_ACK_TIMEOUT_MS]: that 30 s budget is for a mediator
         * whose Redis is still cold, and a user looking at a spinner should not wait on it. A
         * socket that is still down after 10 s is an outage, not a reconnect, and the send fails
         * the way it always has: a chat message goes FAILED for the outbox to replay on the next
         * authenticated connection, and an open or close returns its network error for the
         * user to retry.
         */
        const val SEND_WAIT_FOR_AUTH_MS = 10_000L

        /**
         * How long an action that cannot work without the mediator (a new contact, a group, a
         * whistle, an attachment not yet on the phone) waits for an authenticated socket before it
         * says it needs a connection. Just long enough to cover a socket that is re-authenticating;
         * an outage is not waited out, as a queued chat message is ([SEND_WAIT_FOR_AUTH_MS]).
         */
        const val NETWORK_ACTION_GRACE_MS = 1_500L

        /**
         * How long the socket must stay down before the connection strip shows, so a short drop
         * or a redial does not flash it. The strip goes as soon as the socket is back.
         */
        const val CONNECTION_STRIP_DELAY_MS = 3_000L

        /**
         * How long the liveness probe waits for the mediator's ACK before the socket counts as
         * dead and is redialled. A socket that received any frame after the probe went out is
         * kept even without the ACK: the mediator is serving it. The ACK is decoded on the app's
         * control stage, apart from queued deliveries, but can still be waiting on an unpack Navia
         * runs for them, or the mediator dropped it from its full reply channel.
         *
         * When the app returns to the foreground after at least [LIVENESS_PROBE_MIN_BACKGROUND_MS]
         * away, `WebSocketManager.checkLiveness` sends an ACK frame with no ids on an authenticated
         * socket. The mediator ACKs every authcrypted client
         * frame it decodes and handles without error, and an ACK with no ids always is, so a live
         * mediator answers it. 10 s is what the mediator contract gives every ACK other than the
         * AUTH's (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle"). A probe whose ACK is lost, including one the
         * mediator drops because the socket's ACK channel is full, costs one redial, which is
         * cheap next to sitting on a socket the mediator no longer serves.
         */
        const val LIVENESS_PROBE_TIMEOUT_MS = 10_000L

        /**
         * How long a peer send (`WebSocketRepository.sendRouted` and its variants) waits for the
         * mediator's ACK or NACK of the id of its forward.
         *
         * 10 s is what the mediator contract gives every ACK other than the AUTH's
         * (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle"), as for [LIVENESS_PROBE_TIMEOUT_MS]. The answer is decoded on
         * the app's control stage, apart from queued deliveries, so a backlog of them does not hold
         * it, though it can still wait on an unpack Navia runs for one; the mediator drops it when
         * its reply channel is full. A send that did get through can therefore still go
         * unconfirmed, so every sender is safe to repeat: the receiver files a copy under the
         * message id it already has.
         */
        const val SEND_CONFIRM_TIMEOUT_MS = 10_000L

        /**
         * The most a frame the app writes may take on the wire, in UTF-8 bytes: the 768 KiB that
         * docs/protocols/attachments.md, "Limits" gives every frame the app writes.
         *
         * `MediatorSender` measures every frame before it hands it to OkHttp and refuses a larger
         * one without writing it, keeping its socket. The mediator closes the socket of a client
         * that writes a message over its cap (the mediator `MAX_MESSAGE_SIZE`, which the protocol sets at
         * 1 MiB, above this budget), and every frame OkHttp had queued behind that message is lost
         * with the socket.
         *
         * A chat text is held to `MessageText.MAX_CHAT_TEXT_BYTES` before its row is stored, which
         * keeps its frames under this budget between DIDs the app mints, so the composer can say
         * why instead of the message going FAILED here.
         */
        const val MAX_FRAME_BYTES = 768 * 1024

        /** What the mediator accepts in one message: the mediator `MAX_MESSAGE_SIZE`, the interim 4 MiB of `docs/protocols/attachments.md`, "Limits". */
        const val MEDIATOR_MAX_MESSAGE_BYTES = 4 * 1024 * 1024

        /**
         * The most a frame from the mediator may take on the wire, in UTF-8 bytes: the mediator's cap
         * and a quarter of it again for the delivery wrapper (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle", the 5/4 the
         * gateway's mediator client reads with). OkHttp reads a whole message into memory before it
         * calls the listener, and has no limit of its own, so `WebSocketManager` closes the socket
         * with 1009 on a larger frame, which the mediator never sends, and queues nothing of it.
         */
        const val MAX_INBOUND_FRAME_BYTES = MEDIATOR_MAX_MESSAGE_BYTES / 4 * 5

        /**
         * The most frames that may wait in the inbound pipeline at once, from their receipt on the
         * reader thread until the dispatch stage is done with them. Far above the mediator's
         * delivery window, so only a flood reaches it: `InboundQueues` then refuses the frame and
         * closes the socket itself with 1013. A dropped delivery is not ACKed and comes again after the
         * reconnect.
         */
        const val MAX_INBOUND_QUEUED_FRAMES = 1024

        /**
         * The most characters of frames that may wait in the inbound pipeline at once, counted as
         * [MAX_INBOUND_QUEUED_FRAMES] is. Two bytes of heap each, so 16 MiB; one largest frame and
         * a good number of ordinary ones fit.
         */
        const val MAX_INBOUND_QUEUED_CHARS = 8 * 1024 * 1024

        /**
         * How long the app has to have been in the background before a return to the foreground
         * probes an authenticated socket (`WebSocketManager.checkLiveness`). A shorter absence
         * sends no probe.
         *
         * The mediator logs each probe against the user who sent it, so a probe on every
         * ProcessLifecycleOwner ON_START would tell the mediator about every app open, a few
         * seconds in the camera or the share sheet included, and add a frame and a log line
         * each time.
         *
         * 45 s is just under the mediator 1.2.2's 50 s silence limit: the mediator closes a socket
         * 50 s after the last frame it received on it, Pongs included. A process that runs answers
         * the mediator's 20 s pings at once, and OkHttp's own 30 s ping keeps running while the
         * process runs, so its socket is never that quiet; only a process that was frozen or
         * suspended for most of the absence can have lost its socket to silence. The deadline runs
         * from the last Pong, which can precede the absence by up to 20 s, so in the worst case a
         * socket is dropped after about 30 s away. Such a socket is not probed; OkHttp's ping,
         * which resumes with the process, fails it once its Pong is missing, within about a minute
         * of the return. A default-network change during the absence is covered by the
         * default-network callback, when it registered, which redials whatever the absence. With
         * no socket, a reconnect waiting out its backoff dials at once whatever the absence.
         */
        const val LIVENESS_PROBE_MIN_BACKGROUND_MS = 45_000L

        /**
         * How long `DefaultNetworkTracker` waits after the default network last changed before it acts
         * on the change. A handover between Wi-Fi and cellular reports a burst of default-network
         * callbacks, and this collapses the burst into at most one redial.
         */
        const val NETWORK_CHANGE_REDIAL_DEBOUNCE_MS = 1_000L

        /**
         * How long the session close (a logout, or the close after the app lock) waits, once the
         * socket is down, for the inbound message whose handlers are still running, before it
         * closes Navia anyway.
         *
         * The journal row of that message is already written and its ACK is dropped, so a handler
         * cut off by the close leaves it incomplete until the next session start, which runs its
         * row again. The handlers run their remaining Navia calls on the store that is still open,
         * and the closed key gate keeps any of them from opening it again. 5 s covers a handler's few store reads and writes with room to spare;
         * NaviaManager records 2.3 s for one secure-store call and 2.7–4.9 s for generateDid, both
         * measured under load on the main thread with Navia's first open included. The close holds
         * the session lock while it waits, so a PIN entered then waits as long, and only when a
         * message was in its handlers as the session closed.
         */
        const val SESSION_CLOSE_INBOUND_WAIT_MS = 5_000L

        /**
         * How many deliveries of one frame may fail to unpack with any failure other than
         * `DidCommException.UnpackingException` while the Navia store answers reads, before the app
         * ACKs the frame anyway. The delivery that reaches this count is ACKed, and so is every later
         * one, in case that ACK was lost.
         *
         * A DatabaseException stands for a store, I/O or DID-resolution failure that may clear, so
         * the frame is left for the mediator to redeliver. Navia 1.5.0 still reports two faults of
         * the frame itself that way, and those fail identically on every delivery: a did:peer or
         * did:key DID the frame names that does not resolve (`DIDNotResolved`), such as its
         * sender's or signer's, and a key the frame names that its DID document does not list
         * (`DIDUrlNotFound`). A GeneralException, a Rust panic (UniFFI's `InternalException`) or an
         * exception from outside Navia cannot be pinned on the frame either, and is counted the same
         * way. The mediator keeps 10 unACKed deliveries per consumer, reclaims them after 60 s and
         * has no dead-letter queue, so each such frame would hold a slot of that window for good,
         * across app restarts too, and ten of them would stop delivery to this device.
         *
         * A failure counts only when the store answers the probe read of [STORE_PROBE_CATEGORY]. While
         * the key store stays down every frame fails this way, and each one stays unACKed and
         * uncounted for redelivery, so an outage leaves the inbox where it is. A failure that clears
         * between the unpack and the probe still counts; the probe covers a store that stays down.
         *
         * The trade-off: a frame a sender crafts to fail as one of those two residual kinds holds one
         * of the ten per-consumer window slots for three deliveries, about two minutes at the 60 s
         * reclaim and less across reconnects, where AAR 1.3.2 ACKed it at once. A frame that fails
         * with a GeneralException or an `InternalException`, or that fails outside Navia, holds a
         * slot for the same three deliveries, where without the count it would hold it for good.
         * Either way a sender who keeps sending fresh frames of that kind, about five a minute, can
         * still keep the window full. Navia 1.5.0 (the messaging library 1.1.3) refuses a sender, signer,
         * forward `next` or `from_prior` issuer DID of any method but did:peer and did:key before
         * looking it up, and fails a did:peer or did:key one that panics its method's resolver as
         * malformed. Both arrive as UnpackingException, so no known frame panics the unpack.
         *
         * The cap stays for as long as any unpack failure other than UnpackingException can recur on
         * every delivery of one frame. Navia 1.5.0 reports the other faults of the frame itself as
         * UnpackingException, which is ACKed at once: truncated JSON, a tampered envelope, an
         * authcrypt tag that is too long, an alg that does not match the signer's key, undecodable
         * or unsupported keys (navia-didcomm 1.3.1), and a DID of a method its resolver refuses
         * (the messaging library 1.1.3). The two residual kinds above and navia-didcomm's own
         * `InvalidState` still arrive as DatabaseException, as a key-store failure does, so the
         * store probe and the DatabaseException count stay with it as well. The count is also the
         * only thing that settles a GeneralException, including a panic in the runtime task that
         * runs the unpack, an `InternalException` or a failure from outside Navia, none of which
         * navia-didcomm has a say in; without it such a frame would hold its slot for good again.
         *
         * 3 gives a failure that may still clear two redeliveries to do so, and is the organisation
         * gateway's cap too, so both consumers settle a stuck frame at the same delivery. The two keep
         * a key-store failure out of the count in different ways: the gateway by the messaging library
         * error kind (`IoError`), the app by probing the store. The count is per frame, since the
         * mediator mints a new delivery id for every delivery; see `data/websocket/UnpackAttempts.kt`.
         */
        const val MAX_TRANSIENT_UNPACK_ATTEMPTS = 3

        /**
         * How many frames in a row that Navia refuses as expired or not yet valid, on an
         * authenticated connection, say this phone's clock is wrong. One such queued frame may be
         * its sender's clock; the mediator's own direct frames carry the mediator's time, so one of
         * those says it at once. Any frame that unpacks ends the run.
         */
        const val CLOCK_FAULT_TIME_VERDICTS = 3

        /**
         * How far this phone's clock may be from the `Date` of the mediator's reply to the upgrade
         * request before it is called wrong. Navia refuses a frame whose `created_time` is more than
         * 24 hours ahead of the reader, and the mediator drops such a frame, the AUTH included,
         * without an answer: a phone more than a day ahead gets no frame to fail the time check
         * on. The bound sits an hour short of that day, which leaves room for the header's whole
         * seconds and the time the upgrade took.
         */
        const val CLOCK_FAULT_SKEW_MS = 23 * 60 * 60 * 1000L

        /**
         * How far the wall clock may have moved against the monotonic one since a connection's AUTH
         * was acknowledged before that connection's time verdicts stop counting as the frames' own.
         * A delivery that fails Navia's time check is ACKed only when the clock was right at the
         * AUTH, and a clock set by more than this since is not: the frame is left for the mediator
         * and the connection is redialled, which proves the clock again.
         */
        const val CLOCK_MOVED_AFTER_AUTH_MS = 60 * 60 * 1000L

        /**
         * The Navia storage category `FrameDecoder` reads [STORE_PROBE_KEY] from, to tell a
         * key-store outage from a fault of the frame when an unpack fails with anything but
         * `DidCommException.UnpackingException`. The app keeps this category empty, so a healthy store
         * answers the read with an empty string, and a store that is down throws.
         *
         * Navia 1.5.0 (the messaging library 1.1.3) labels a key-store failure `IoError`, a kind of its
         * own, but its FFI hands it to the app as the same DatabaseException as the frame faults that
         * still arrive that way (a DID that does not resolve, a key its DID document does not list).
         * Only the message text differs, and the app settles an unpack failure by its exception class
         * alone. The organisation gateway, on the same the messaging library, sees the error kind itself
         * (`IoError`) and leaves every key-store failure for redelivery uncounted, because while the
         * store is down every frame fails that way and giving up would drop the inbox. The probe is
         * the app's equivalent: a failed read leaves the frame unACKed and uncounted, and a frame
         * fault still counts toward [MAX_TRANSIENT_UNPACK_ATTEMPTS] because the store answers.
         *
         * Letters, digits and `-` only, which navia's `validate_storage_category` accepts.
         */
        const val STORE_PROBE_CATEGORY = "nyx-store-probe"

        /**
         * The key the store probe reads under [STORE_PROBE_CATEGORY]; the entry stays absent.
         * Letters and digits only, which navia's `validate_storage_key` accepts.
         */
        const val STORE_PROBE_KEY = "sentinel"

        /**
         * How many frames [MAX_TRANSIENT_UNPACK_ATTEMPTS] is counted for at once, one SHA-256
         * digest each.
         *
         * The mediator has at most 10 deliveries in flight per consumer, so a thousand leaves ample
         * room for every frame that can be failing at one time, and the bound keeps a long-lived
         * process from growing the map without end. When it is full, the frame recorded least
         * recently makes room, so a frame that keeps coming back keeps its count. The organisation
         * gateway uses the same bound.
         */
        const val UNPACK_ATTEMPTS_CAPACITY = 1_000

        /**
         * How long a settled (DONE or DEAD) row of the inbound journal is kept before the prune
         * deletes it.
         *
         * A row must outlive the redelivery of a delivery whose ACK was lost: the copy is
         * recognised as a duplicate only while its row is still there, and without it the
         * handlers would run the message a second time. The mediator keeps an unACKed entry with
         * no time expiry, so no window covers every case; 31 days covers a device that stays
         * offline for weeks, and is one day past the 30-day `expires_time` the library puts on a
         * frame, so a frame whose row is gone is refused as expired before it reaches a handler.
         * A PENDING row is never pruned.
         */
        const val INBOX_JOURNAL_RETENTION_MS = 31L * 24 * 60 * 60 * 1_000

        /**
         * How long a connection has to stay authenticated before `InboundPipeline` prunes the
         * settled journal rows older than [INBOX_JOURNAL_RETENTION_MS].
         *
         * 5 min is long past the mediator's 2 s dead-owner grace and its 60 s reclaim of unACKed
         * deliveries, so the previous session's backlog has been redelivered and de-duplicated
         * against the rows before any of them is deleted. A connection replaced or lost within
         * the delay prunes nothing.
         */
        const val INBOX_JOURNAL_PRUNE_SETTLE_MS = 5L * 60 * 1_000

        /**
         * The shortest time between two prunes of the inbound journal in one process, so a
         * flapping connection does not run a delete on every re-authentication.
         */
        const val INBOX_JOURNAL_PRUNE_INTERVAL_MS = 24L * 60 * 60 * 1_000

        /**
         * How many runs of the handlers one journaled frame gets before it is given up on (DEAD)
         * and its delivery ACKed. A run is counted when it starts, so one that fails or never
         * returns spends its attempt; one cut short by the session closing gives it back. A failed
         * run sends no ACK, so the mediator redelivers the frame; a PENDING row is also replayed
         * at every session start.
         */
        const val INBOX_MAX_HANDLER_ATTEMPTS = 5
    }

    /**
     * Whistle handshake constants (`docs/protocols/whistles.md`, "Handshake messages") and the link's (`docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle").
     */
    object Whistle {
        /**
         * How many times a `whistle-open` leaves, counting the first send, before the source is told
         * it was not delivered. With the busy resends ([BUSY_MAX_RESENDS]) at most five opens leave
         * per whistle, under the mediator's first-contact cap of five a day per account.
         */
        const val OPEN_MAX_ATTEMPTS = 3

        /** The shortest time between two sends of one open, so a link that flaps does not use the attempts up in seconds. */
        const val OPEN_MIN_GAP_MS = 4_000L

        /** How many times a `busy` answer resends the same open, under its id and nonce. */
        const val BUSY_MAX_RESENDS = 2

        /** `retry_after_s` of a `busy` answer is held to this range, in seconds; [BUSY_DEFAULT_RETRY_S] when it names none. */
        const val BUSY_MIN_RETRY_S = 60L
        const val BUSY_MAX_RETRY_S = 3_600L
        const val BUSY_DEFAULT_RETRY_S = 900L

        /** How long the mediator's hello may take after the socket opens. */
        const val HELLO_TIMEOUT_MS = 60_000L

        /** How long the AUTH's ACK may take after the AUTH is written. */
        const val AUTH_ACK_TIMEOUT_MS = 60_000L

        /** How long a send waits for the mediator's answer; a send that does not hear stays queued. */
        const val SEND_CONFIRM_TIMEOUT_MS = 45_000L

        /** How long the link of a confirmed open stays up for the organisation's accept. */
        const val ACCEPT_HOLD_MS = 60_000L

        /** How long a close waits for the link to come up before it reports no connection. */
        const val CLOSE_WAIT_FOR_LINK_MS = 60_000L

        /** The search for a proof of work may run this long; a phone that cannot do it by then redials. */
        const val POW_DEADLINE_MS = 90_000L

        /** The most bits of proof of work the client solves; a hello that asks for more is not answered. */
        const val POW_MAX_BITS = 28

        /** A link closes after this long with no frame either way, nothing awaiting an answer, not pinned and no hold. */
        const val LINK_IDLE_CLOSE_MS = 10_000L

        /** The redial backoff of a link that still has a reason to connect: doubled from the first to the last, spread by [REDIAL_SPREAD]. */
        const val REDIAL_FIRST_MS = 2_000L
        const val REDIAL_MAX_MS = 60_000L
        const val REDIAL_SPREAD = 0.25

        /** How often a waiting link asks for Tor to start again while it is wanted and the app is visible. */
        const val TOR_START_REPEAT_MS = 30_000L

        /** The WebSocket ping interval of a link, in seconds; the mediator pings every 20 s and drops a socket silent for 50 s. */
        const val PING_INTERVAL_S = 20L

        /** On each return to the foreground: the first poll comes after a random time in this range, in milliseconds ... */
        const val POLL_FIRST_MIN_MS = 5_000L
        const val POLL_FIRST_MAX_MS = 45_000L

        /** ... and each next link after a random time in this one. */
        const val POLL_GAP_MIN_MS = 2_000L
        const val POLL_GAP_MAX_MS = 20_000L

        /** How long a message waits for Tor before the banner offers a way out, in milliseconds. */
        const val WAITING_FOR_TOR_STALLED_MS = 180_000L
    }

    /**
     * The wake log and the connection strategy of the maximum anonymity mode (`docs/protocols/mailboxes.md`).
     */
    object Mailbox {
        /** A mailbox link closes after this long with no frame either way, nothing awaiting an answer, not pinned and no hold. */
        const val LINK_IDLE_CLOSE_MS = 120_000L

        /** The mediator's refusal of a lower restore count closes the socket with this code. */
        const val SUPERSEDED_CLOSE_CODE = 4001

        /** The tag key of a mailbox's wake log registration, in bytes. */
        const val WAKE_KEY_BYTES = 32

        /** Tags a mailbox may have in the log per day, and the bytes of one tag and of a log page's header. */
        const val TAGS_PER_DAY = 48
        const val TAG_BYTES = 8
        const val LOG_HEADER_BYTES = 16
        const val LOG_MAX_ENTRIES = 65_536

        /** The Tor isolation key of the wake stream and the log reads. */
        const val WAKE_ISOLATION_KEY = "nyx-wake"

        /** The fixed text the stream's proof of work uses in place of a DID, and the most bits solved. */
        const val WAKE_POW_TEXT = "wake"
        const val WAKE_POW_MAX_BITS = 28

        /** How often the closed app reads the log, in minutes. */
        const val WAKE_JOB_INTERVAL_MIN = 30L

        /** How long a closed-app pass waits for Tor to be ready, and the longest it reads. */
        const val WAKE_TOR_READY_MS = 150_000L
        const val WAKE_PASS_MAX_MS = 240_000L

        /** The log keeps this many days, today's included. */
        const val WAKE_RETENTION_DAYS = 7

        /** The closed app holds tags this many days past today, and the slot list is padded to a multiple of [WAKE_SLOT_PAD]. */
        const val WAKE_AHEAD_DAYS = 7
        const val WAKE_SLOT_PAD = 16

        /** Stream reconnects: doubled from the first to the last. */
        const val WAKE_REDIAL_FIRST_MS = 5_000L
        const val WAKE_REDIAL_MAX_MS = 300_000L

        /** The most mailbox links up at once; the pinned chat's is one of them. */
        const val HOT_MAX = 4

        /** A mailbox link closes after this long with no frame either way. */
        const val MAILBOX_IDLE_CLOSE_MS = 120_000L

        /** Catch-up: the first dial after a random time up to this, then gaps that average [CATCH_UP_GAP_MEAN_MS] and stay in range. */
        const val CATCH_UP_FIRST_MAX_MS = 3_000L
        const val CATCH_UP_GAP_MEAN_MS = 8_000L
        const val CATCH_UP_GAP_MIN_MS = 2_000L
        const val CATCH_UP_GAP_MAX_MS = 30_000L

        /** The daily main connection at Maximum: the next is due a random time after the last one. */
        const val MAIN_DIAL_GAP_MIN_MS = 12 * 60 * 60 * 1_000L
        const val MAIN_DIAL_GAP_MAX_MS = 36 * 60 * 60 * 1_000L

        /** A due one first waits this long, at random, apart from the mailbox links an opened app dials; at most [MAIN_DIAL_APART_LATE_MS] when a scan is within [MAIN_DIAL_LATE_MS] of its end. */
        const val MAIN_DIAL_APART_MIN_MS = 30_000L
        const val MAIN_DIAL_APART_MAX_MS = 180_000L
        const val MAIN_DIAL_APART_LATE_MS = 60_000L
        const val MAIN_DIAL_LATE_MS = 48 * 60 * 60 * 1_000L

        /** The wait for it to connect, for another try if it did not, and its length: past [Invite.DRAIN_SETTLE_MS]. */
        const val MAIN_DIAL_WAIT_MS = 5 * 60 * 1_000L
        const val MAIN_DIAL_RETRY_MS = 60 * 60 * 1_000L
        const val MAIN_DIAL_HOLD_MS = 180_000L

        /** The sweep: the gap between two mailboxes, in milliseconds. */
        const val SWEEP_GAP_MIN_MS = 30_000L
        const val SWEEP_GAP_MAX_MS = 90_000L

        /** A mailbox with traffic in this many days is swept once a day, any other once a week. */
        const val SWEEP_ACTIVE_WINDOW_MS = 14L * 86_400_000L
        const val SWEEP_ACTIVE_PERIOD_MS = 86_400_000L
        const val SWEEP_IDLE_PERIOD_MS = 7L * 86_400_000L
    }

    /**
     * Invitation / pairing constants
     */
    object Invite {
        /**
         * How long a QR code or link works, as the app says it, counted from when it was generated.
         * An INVITE is judged by [INVITE_KEY_TTL_MS].
         */
        const val PENDING_CONNECTION_TTL_MS = 86_400_000L // 24 hours

        /**
         * How long the mediator keeps the ML-KEM key of a QR code or link (`PREKEY_TTL` in navia-server). An INVITE that
         * reached the mediator later than this is rejected without a modal. It is two hours longer than the 24 hours the
         * app shows: until the key is gone the other person's app still opens the code, and refusing it then would leave
         * them waiting for an accept that cannot come.
         */
        const val INVITE_KEY_TTL_MS = 26L * 60 * 60 * 1_000 // 26 hours

        /** How long a one-time word code lives: its slot at the mediator and the offer behind it. Fixed, the same as a QR code. */
        const val CODE_TTL_MS = 86_400_000L // 24 hours

        /** How many word-code slots the mediator lets one account hold at once; a new code at this count first revokes the oldest one nobody requested. */
        const val MAX_LIVE_CODES = 16

        /**
         * How long after a code, QR code or link ran out this device still answers a request for it: one side or the
         * other may be offline, and the INVITE waits in the mediator's queue or for the owner's answer.
         */
        const val CODE_REQUEST_WINDOW_MS = 7L * 24 * 60 * 60 * 1_000 // 7 days

        /**
         * How long an invite can still be accepted, counted from when it was generated. The side that
         * opened it waits as long, counted from when it did, so it never gives up before the owner must.
         */
        const val PENDING_REQUEST_TTL_MS = PENDING_CONNECTION_TTL_MS + CODE_REQUEST_WINDOW_MS // 8 days

        /**
         * How long a main connection has to go without a delivery before all that waited at the mediator is taken as
         * received, so that an invite with no request can go: twice the 60 s after which the mediator sends an unACKed
         * delivery again.
         */
        const val DRAIN_SETTLE_MS = 120_000L

        /**
         * How long this device keeps trying to finish an accept whose INVITE-ACCEPT the mediator
         * never confirmed, counted from when the accept was recorded
         * (`PendingConnection.acceptedAt`).
         *
         * Separate from [PENDING_CONNECTION_TTL_MS] on purpose. That TTL counts from when the QR
         * code was generated and stops strangers replaying a nonce. A recorded accept has already
         * bound the nonce to one sender, and that sender may already show the chat as live, so it
         * gets time counted from the accept, not from the QR code. Every message the scanner sends
         * until then lands in a hidden conversation.
         */
        const val UNCONFIRMED_ACCEPT_TTL_MS = 30L * 24 * 60 * 60 * 1_000 // 30 days

        /**
         * How long to wait before sending an accept again when the mediator did not confirm it
         * and the socket stayed up (`ResumeUnconfirmedInviteAcceptsUseCase.resumeUntilCancelled`).
         * An accept whose socket dropped is sent again on the next authenticated connect instead.
         */
        const val UNCONFIRMED_ACCEPT_RETRY_DELAY_MS = 30_000L

        /** Nonces are 128-bit values rendered as lower-case hex. */
        const val NONCE_HEX_LENGTH = 32

        /** Upper bound on the display name carried in a QR payload. */
        const val MAX_QR_NAME_LENGTH = 64

        /** Every DID exchanged through the QR flow is a peer DID. */
        const val DID_PEER_PREFIX = "did:peer:"
    }

    /**
     * Group chat constants.
     */
    object Group {
        /**
         * The most entries of one `group-members` roster frame that the app applies. Entries past
         * this bound are dropped, and a fixed-text warning is logged.
         *
         * The bound is per frame, not per group: rosters only add members, so later frames and
         * accepts can grow a group past it, and nothing else in the app bounds a group's size. A
         * group message is packed and sent once per member, so a group in real use stays well
         * below 256.
         *
         * The roster is built by a co-member, and every entry naming a DID the group does not list
         * yet costs a lookup and an insert inside the transaction that holds the database write
         * lock, while the single inbound pipeline waits for it. The bound keeps one frame with
         * thousands of entries from stalling both.
         */
        const val MAX_ROSTER_ENTRIES = 256

        /**
         * The most `group-remove` frames one group keeps from one sender who is a current member of
         * it, while we do not know who created the group (`docs/protocols/groups.md`, "Leaving and removal"). A new one past
         * the bound pushes out that sender's oldest, and nobody else's.
         *
         * Any authenticated sender who knows the group id can have a removal kept, because only
         * the creator, once known, tells a valid one from the rest. The bound keeps such frames
         * from growing the table without end, and keeping it per sender keeps one sender's frames
         * from pushing out the creator's.
         */
        const val MAX_PENDING_REMOVALS_PER_MEMBER = 64

        /**
         * The most `group-remove` frames one group keeps, all together, from senders that are not
         * a current member of it, while we do not know who created the group (`docs/protocols/groups.md`,
         * E4.1b). A new one past the bound pushes out the oldest of those, never a current
         * member's.
         *
         * Such a sender is a DID the group has no row for yet (anybody can mint one), or a member
         * who left since. The bound is shared because a flood of fresh DIDs would fill any bound
         * per sender, one row each.
         */
        const val MAX_PENDING_REMOVALS_FROM_NON_MEMBERS = 16

        /** How long a kept `group-remove` waits for its sender to turn out to be the group's admin: as long as the mediator holds a queued leave. */
        const val PENDING_REMOVAL_MAX_AGE_MS = 30L * 24 * 60 * 60 * 1000

        /**
         * How long a linked device holds its own `group-leave` of a group the account administers, when it leaves because its main
         * device did. Only the main device's frames name the next admin, so they have to land first.
         */
        const val LINKED_ADMIN_LEAVE_HOLD_MS = 10L * 60 * 1000

        /** How far the mediator's time of a removal of us may be from our clock, either way, for it to count as taken as it arrived. */
        const val LIVE_REMOVAL_WINDOW_MS = 10L * 1000

        /** The longest wait before the members are told that we were removed, when the removal was taken as it arrived. */
        const val REMOVED_ANSWER_MAX_DELAY_MS = 30L * 1000

        /** How long the session with an admin who left from a linked device waits for their own phone. */
        const val KEPT_SESSION_MAX_AGE_MS = 30L * 24 * 60 * 60 * 1000

        /**
         * The most chat and attachment frames one group keeps for senders its roster does not name
         * yet. A frame past the bound pushes out the oldest one of the sender who holds the most
         * ([MAX_PENDING_FRAMES_PER_SENDER] caps each), so a stranger's flood loses its own frames
         * before a member's.
         */
        const val MAX_PENDING_FRAMES_PER_GROUP = 200

        /** The most of those one sender may hold, so a stranger's flood cannot push out a member's first messages. */
        const val MAX_PENDING_FRAMES_PER_SENDER = 50

        /**
         * The most bytes of frames one group keeps, trimmed like [MAX_PENDING_FRAMES_PER_GROUP].
         * A frame is read back whole in a cursor window of about 2 MiB, so the two frame caps
         * below keep every row far under it.
         */
        const val MAX_PENDING_BYTES_PER_GROUP = 4 * 1024 * 1024

        /** The largest chat frame held: a chat text of up to 192 KiB (`MessageText.MAX_CHAT_TEXT_BYTES`) and its envelope. */
        const val MAX_PENDING_CHAT_FRAME_BYTES = 256 * 1024

        /** The largest attachment descriptor frame held; a descriptor is a few KiB of metadata. */
        const val MAX_PENDING_ATTACHMENT_FRAME_BYTES = 64 * 1024

        /** How long such a frame waits for the roster before it is dropped: 7 days. */
        const val PENDING_FRAME_MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000

        /**
         * The most members a group has, ourselves included. A group has no group key:
         * a message is one Olm encryption and one pack per
         * member, and a group of N costs N(N-1)/2 handshakes, so the size is bounded. An invite that
         * would go past it is refused, an accept past it is not linked, and a roster entry past it
         * is not added.
         */
        const val MAX_MEMBERS = 100

        /**
         * How long a member has to have been silent before what it may have missed is sent again
         * (`docs/protocols/groups.md`, "A member who was away"): the 30 days the mediator keeps a frame, less one.
         */
        const val CATCH_UP_ABSENCE_MS = 29L * 24 * 60 * 60 * 1000

        /** How long before we took a frame its sender may have been away already: the 30 days the mediator keeps a frame, and one more. */
        const val CATCH_UP_LOOK_BACK_MS = 31L * 24 * 60 * 60 * 1000

        /** A change noted more recently than this still waits for every member at the mediator, even when we heard of it a week late. */
        const val CATCH_UP_KEPT_MS = 23L * 24 * 60 * 60 * 1000

        /** How many members of a group answer one who is back, on average, besides the creator. */
        const val CATCH_UP_HELPERS = 10

        /** Each answer leaves at a random moment between these two, so they do not arrive together. */
        const val CATCH_UP_MIN_DELAY_MS = 30_000L
        const val CATCH_UP_MAX_DELAY_MS = 180_000L
    }

    /**
     * Pairwise Olm ratchet constants.
     */
    object Ratchet {
        /** The most sessions kept per (our DID, peer DID) pair; the oldest beyond it go. */
        const val MAX_SESSIONS_PER_PAIR = 4

        /** The least time between two `init {failed}` the app sends one peer (ms). */
        const val INIT_FAILED_MIN_INTERVAL_MS = 10L * 60 * 1_000

        /** A pair younger than this gets a restore `init` as often as [INIT_FAILED_MIN_INTERVAL_MS] allows (ms). */
        const val RESTORE_YOUNG_PAIR_MS = 24L * 60 * 60 * 1_000

        /** The least time between two restore `init` to a pair older than [RESTORE_YOUNG_PAIR_MS] (ms). */
        const val RESTORE_OLD_PAIR_INTERVAL_MS = 7L * 24 * 60 * 60 * 1_000

        /** An `init` whose outer `created_time` is older than this is refused (ms). */
        const val INIT_MAX_AGE_MS = 30L * 24 * 60 * 60 * 1_000

        /** The most `init` frames from unknown group DIDs held while no roster lists them. */
        const val MAX_HELD_INITS = 64

        /** How long a held `init` waits for a roster to list its sender (ms). */
        const val HELD_INIT_TTL_MS = 10L * 60 * 1_000

        /** The most undelivered outgoing messages re-enqueued to one peer after a reset. */
        const val MAX_RESEND_PER_PEER = 500

        /**
         * The least time between two resends of history to one peer (ms). An `init` that asks for a
         * resend is taken whenever it is newer than the last, so what it costs the device (up to
         * [MAX_RESEND_PER_PEER] messages, twice over in a group) is bounded here instead: a resend
         * that comes sooner stays owed and is sent when the time is up.
         */
        const val RESEND_MIN_INTERVAL_MS = 10L * 60 * 1_000

        /** How old an outgoing message may be and still be re-enqueued after a reset (ms). */
        const val RESEND_MAX_AGE_MS = 30L * 24 * 60 * 60 * 1_000
    }

    /** How the Tor controller judges a route blocked and where it goes next (`data/tor/TorRouteWatch`). */
    object Tor {
        /** No verdict on a connection that has barely started. */
        const val ROUTE_MIN_MS = 15_000L

        /** A stall that Arti names must last this long before it counts: it can clear on its own. */
        const val STALL_CONFIRM_MS = 10_000L

        /** Active time without a higher bootstrap percentage that judges a direct connection blocked. */
        const val NO_PROGRESS_DIRECT_MS = 40_000L

        /** The same for webtunnel: one TLS hop to the bridge. */
        const val NO_PROGRESS_WEBTUNNEL_MS = 75_000L

        /** The same for Snowflake: the broker and WebRTC come before the first tick. */
        const val NO_PROGRESS_SNOWFLAKE_MS = 120_000L

        /**
         * Every window of a session that has been Ready is this much longer: a route that worked is
         * more likely to have lost one connection than to have become blocked.
         */
        const val AFTER_READY_PATIENCE = 4

        /** Every window doubles after a round in which every route failed, up to this factor. */
        const val PATIENCE_MAX = 8

        /** A handover between networks settles within this time. */
        const val NETWORK_SETTLE_MS = 2_000L

        /** A network change tries direct again only this long after direct was judged blocked. */
        const val NETWORK_PROBE_FLOOR_MS = 600_000L

        /** The period of the route clock. */
        const val TICK_MS = 1_000L
    }

    /**
     * Attachment constants (`docs/protocols/attachments.md`, "Lifetimes").
     */
    object Attachments {
        /**
         * R: how long the mediator keeps an uploaded blob, counted from its upload. It answers
         * `gone` for any object this old or older.
         */
        const val BLOB_RETENTION_MS = 30L * 24 * 60 * 60 * 1_000

        /**
         * R − 1 day: an outbox replay or a resend reuses an uploaded blob only while
         * `uploaded_at` plus this is still ahead by the local clock, so the descriptor reaches its
         * recipients while the blob is still there to fetch. Past it, the message stays `FAILED`
         * and a resend sends it as a new message, with a new upload under a new key.
         */
        const val REPLAY_WINDOW_MS = BLOB_RETENTION_MS - 24L * 60 * 60 * 1_000
    }

    /**
     * Validation constants
     */
    object Validation {
        const val MIN_DISPLAY_NAME_LENGTH = 2
        const val MAX_DISPLAY_NAME_LENGTH = 25
        const val MAX_MESSAGE_LENGTH = 1000
        const val MAX_NICKNAME_LENGTH = 50
        const val DISPLAY_NAME_PATTERN = "^[a-zA-Z0-9\\s_-]+$"
    }

    /**
     * UI/Animation constants
     */
    object UI {
        const val COUNTDOWN_INTERVAL_MS = 1000L // 1 second

        /** How long after a refused biometric cipher, on an unlocked phone, the login asks for one again. */
        const val BIOMETRIC_SECOND_TRY_DELAY_MS = 1_500L
    }

    /**
     * Logging constants
     */
    object Logging {
        const val MAX_BODY_LOG_SIZE = 4096 // 4KB
        const val PERFORMANCE_THRESHOLD_MS = 1000L // Log operations slower than this
    }

    /** The two on-disk stores: Room under the databases directory, Navia's under the files directory. */
    object Database {
        const val ROOM_FILE = "nyx_encrypted.db"
        const val NAVIA_FILE = "navia.db"
    }

    /**
     * The public site the app links to
     */
    object Site {
        /** Every page sits under its language, as `/<language code>/<page>/`. */
        const val BASE_URL = "https://nyxchat.co"
    }

    /**
     * Miscellaneous constants
     */
    object Misc {
        const val PACKAGE_NAME = "com.nyx.nyxchat"
    }
}
