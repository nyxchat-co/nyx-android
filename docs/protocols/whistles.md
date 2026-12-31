# Whistles

> The wire format is specified in section 12. Whistles of the [protocol specification](https://github.com/nyxchat-co/navia/blob/main/docs/protocol.md). This page covers what the Android app does with it.

A whistle is an anonymous conversation between a source (this app) and an organisation: a newsroom, an NGO, a
public body. The organisation runs a gateway that holds its inbox; operators answer from a web client. This
document is the contract the source app implements and the gateway has to match. Everything is a DIDComm
message sent through the mediator, like a chat; what is specific to whistles is below.

Types are under `https://didcomm.org/`. Bodies are JSON objects. Every peer frame carries a proven sender
(Navia reports `authenticated`), and the app drops anything that does not.

## Identities

- **Whistle DID**: a DID made for one whistle, linked to no other DID of the device. The app never reuses one
  across organisations or whistles.
- **Opener DID**: one per organisation, from the directory. It receives `open` and sends `accept`, `busy` and
  some closes. It never carries content.
- **Thread DID**: one per whistle, minted in an operator's browser. Its keys are sealed under a key only
  operators hold, so the gateway never holds a key that opens the content of a thread.

## Signed directory

The mediator serves the list of organisations; the app never talks to an organisation's own domain.

- `GET /orgs` returns the whole list (strong `ETag`, `If-None-Match` gives `304`), `GET /orgs/{id}` one signed
  entry, `GET /orgs/{id}/logo.png` the logo. There is no server-side search: the server never learns which entry a
  device looks at until a whistle is opened.
- The document carries `version` (strictly increasing; the client ignores a lower one), `generated_at`,
  `expires_at` (at most 45 days after generation), `orgs[]` and `sig`. An entry has `id`, `name`, `kind`,
  `topics`, `did` (the opener DID), `languages`, `countries`, `verified`, `active`, `retention_days` and more.
  All numbers are integers.
- The signature is Ed25519 over the document without `sig`, serialised as RFC 8785 JSON Canonicalization. The
  app embeds a map of key ids to public keys: a production signing key and an offline standby, plus a development
  key in debug builds only. A document with an unknown key id, another algorithm or a bad signature is refused
  whole. The signing key is never on the mediator. The Rust and Kotlin test suites check one shared vector
  (`directory_fixture.json`).
- A fetched document is expired when `now > expires_at + 24 h`. It is refused like a bad signature, reported as
  expired so the person checks the device clock, and not cached. The cached list keeps rendering for open threads;
  a new whistle cannot be opened because opening needs a live `GET /orgs/{id}`.
- Before opening a whistle the app re-fetches the entry, verifies it and requires `active` and the same `did`
  the person saw. Redirects are never followed (pins hold for the mediator host only). Logos load only from the
  mediator, never from an organisation.

## Transport: one socket over Tor per whistle

A whistle account never uses the main socket. Everything it sends or receives goes over a WebSocket of its own to
the mediator's onion service, through Tor, on a SOCKS isolation key of its own (the whistle DID), so two whistles
never share a circuit. The directory, the pre-open refresh, logos and attachment bytes also go over Tor, from a
separate fixed isolation key so the organisation a device looks at is not seen next to a whistle account.

- **Hosts.** One or more onion addresses baked into the build; a failed dial tries the next. The client resolves
  no name, follows no redirect and sends only `User-Agent: nyx` and `Accept-Language: en`. A frame over 256 KiB is
  not sent. The mediator pings every 20 s and drops a socket silent for 50 s.
- **Handshake.** The mediator speaks first with a `navia/1.0/hello` carrying a 16-byte challenge and a
  proof-of-work requirement: `bits_known` for an account it has accepted before, `bits_new` otherwise. The client
  finds the least `n` such that `SHA-256("nyx-pow-1" || challenge || whistle DID || n as 8 bytes little-endian)` has
  that many leading zero bits, and refuses more than 28 bits. The AUTH is packed from the whistle DID to the
  mediator DID with the challenge, the client platform and build, and the proof. A plaintext `pow_required` makes
  the client forget it was known and dial once more at full cost.
- **When it connects.** Only with a reason: something is owed (a send, an open), a poll, the whistle on screen, or
  the 60 s hold after a confirmed open. A poll runs on each return to the foreground, once per open whistle, the
  first after a random 5 to 45 s and each next one 2 to 20 s later, in random order. A failed dial is retried after
  2 s, doubling to 60 s with a quarter of spread. The link closes after 10 s with nothing in flight. There is no
  push and no background work for a whistle; in the background the links close and nothing dials until the app is
  shown again.
- **Sends.** A message into a link that is not authenticated is not packed (the ratchet does not advance); the row
  stays `SENDING` and the link sends the owed frames in order once it is up. A thread whose message has waited for
  Tor for 3 minutes offers "Connection settings".
- **Tor settings.** Settings, Advanced, Tor shows Tor's state and the route in use. `TorController` picks the route:
  it connects directly and, when a connection makes no progress, moves to a bridge by itself (pasted webtunnel
  lines when there are any, else Snowflake; never both), starting again from direct on a network change and on a
  cold start. A connection that had been ready is given four times as long before it is judged blocked, and such a
  verdict is not remembered. "Always use a bridge" removes the direct attempt. It makes no request of its own to
  find out whether Tor is blocked. The switch and the lines are kept in the encrypted preferences, with one bit:
  direct was blocked and a bridge worked. "Reset Tor" deletes Tor's state and that bit, and keeps the choice.

The setting "Use Tor for all chats" moves the main account the same way (same hosts, own isolation keys for the
socket and for blobs; the AUTH adds `"account": "main"`). It is off until chosen, a stored value that cannot be
read counts as on, and nothing but the person's own tap ever moves a chat back to the clearnet: the confirmed one
in Settings, or the button of the offer of Standard below. With it
on, link previews are off and every clearnet client of the app refuses requests before any DNS lookup.

Its socket pings every 30 s (a whistle's every 20 s), and its open, from the SOCKS connect to the answer of the
upgrade, ends after 90 s. While Tor is still starting no dial is made and no backoff is counted (a Tor that cannot be
started backs off as a failed dial does); after two dials that did not authenticate, the socket's port is closed and
opened again, so the next one takes another circuit.

The chats say nothing about a short wait: the strip appears after 20 s of waiting (30 s until the first connection of
a session) and says that Tor is slow after 90 s. Waiting adds up over drops and is paid back second for second while
connected, at most 90 s of it is remembered, it stands still in the background, while the phone is offline and while
nothing dials, and a lock forgets it. "Waiting for network" is shown as before. Nothing moves to the clearnet by
itself.

**The offer of Standard.** A second count, apart from that one, is the time Tor has not been connected since the
socket last authenticated; it is not paid back, and an authenticated socket, a lock or a level without Tor ends it.
While Tor is connected it does not grow: a server that stays silent, or is made to, brings up the strip and nothing
more. At 3 minutes once a full round of routes has failed, and at 5 minutes otherwise, a sheet offers Standard:
only past the PIN, with the app in front, the phone online (a sign-in portal is not) and neither Tor nor the
server's frames calling the clock wrong, and never as a notification. A round in which the phone lost its network
after a route had been judged is not a failed one. Once due it stays for the rest of that wait. "Keep waiting"
(the default, and what Back does) holds it until the socket has authenticated once, and after the second one the
process offers no more. The sheet comes up unasked, so for its first second, each time it comes up or back in front
of what lay over it, nothing on it or beside it answers. At Medium on the main device the one tap runs the same
change as Settings. Maximum gets no tap, only the way to the privacy level, because leaving it moves chats off
their mailboxes over time and over Tor. A linked device goes no lower than the level its main device last told it,
or its own raise since: below that, or while it was told none, it is told where the level is set.

That tap stores, in the same commit as the level, one more key of the encrypted preferences
(`privacy_level_return`: the name of the level left), which makes the chat list offer the way back: at the first
chance in a process, after the phone moved to another network, after a tap on it that failed and a day after the
list last drew it, until the app leaves the foreground. While the key is there the push transport stays the one of
the level left ([push](push.md)). Any change of the level, a sign-out and an erase remove it, and it is in no backup.
By a rule of the code the chat list reads it only past the PIN; the push registrar reads it, like the level,
whenever it picks a transport. Nyx moves in neither direction by itself.

Calls are offered on that main onion session too: it lists `call/2` and `ice-servers/1`, the call signals and TURN
requests travel over Tor, and only the call's media leaves it, from the phone's own address to the Nyx call relay.
A call never changes the privacy level. Before it, on both sides, the app shows the IP sheet (our DID is a mailbox, or
the device uses Tor, read fresh at each decision); no TURN request and no call signal goes out before it is confirmed.
A whistle session lists no call feature.

## Handshake messages

**`navia-whistle/2.0/open`**, source to opener DID. Body: `org_id`, `nonce` (32 random bytes, base64url) and
`protocol: "2.0"`, and nothing else; there is no text, because the gateway holds the opener DID's key, so
nothing the source writes is packed to it. It is the only bare message of a whistle besides the accept and closes
from the opener DID. The app stores a pending record keyed by the nonce and a local conversation in status
`PENDING`; messages written meanwhile are stored `SENDING` and queued.

- An open the mediator did not confirm is sent again under the same `id` and nonce, at least 4 s apart; an ACK or
  a `replayed` NACK confirms it. After 3 sends the queued messages are marked `FAILED` (with a resend); the
  pending record stays, so a late accept still activates the whistle.

**`navia-whistle/2.0/accept`**, opener DID to source. Body: `org_id`, the echoed `nonce`, `thread_id`,
`thread_did`, `rk` (the thread DID's ratchet bundle: `ik`, `otk`, `kem` and `caps`), optionally `org_name`,
`auto_reply`, and the organisation's `features` and `attachments`. The accept is padded to a fixed size rung so
its length reveals nothing. The app requires the sender to be authenticated and checks, in order: `from` is the
recorded opener DID, `to[0]` is the whistle DID, `nonce` and `org_id` match, `rk` is complete (a `kem` of
1 184 bytes), and `thread_did` is a valid `did:peer:2` that is not the whistle, opener or mediator DID or a DID
the device already routes on. It then starts the outbound ratchet session from `rk`, rebinds the organisation
participant from the opener DID to `thread_did`, sets the whistle `ACTIVE`, sends the queued messages to the
thread DID, stores `auto_reply` as an inbound message and deletes the pending record. A repeated accept changes
nothing. Under 2.0, a `1.0` accept is ignored.

**`navia-whistle/2.0/busy`**, opener DID to source: the organisation has no thread DID free. Body: `org_id`, the
open's `nonce`, `retry_after_s`. The whistle stays `PENDING`. The app resends the open after `retry_after_s`
clamped to 60 to 3 600 s (900 s when absent), with the same id and nonce, at most twice, so an open leaves at
most five times in total. A `busy` that does not match a pending whistle is ignored.

**`navia-whistle/1.0/close`**, either direction. Body: `thread_id` (the source may omit it), `reason`
(`resolved`, `no_action`, `source_left`, `policy`, `expired`) and an optional `note` of at most 2 000 characters.
The receiver marks the conversation `CLOSED`: messages stay readable, sending stops. The sender must be
authenticated. A close of a `PENDING` whistle is local and sends nothing; if the accept arrives later, the app
sends a `source_left` close to the thread DID and the whistle stays `CLOSED`. An organisation that cannot pack from
the thread DID (inactivity or retention) sends the close from the opener DID with `reason`, `org_id` and
`thread_did` and no note; the app honours it only for a `PENDING` or `ACTIVE` whistle whose opener DID, `org_id` and
thread match.

**`navia-whistle/2.0/thread-rebind`**, organisation to source, only inside the thread's ratchet session. When an
organisation rotates its vault keys after removing a seat, a browser moves each open thread to a new thread DID
`N` under the new keys and tells the source: body `thread_did` and a new `rk`. The old lineage keeps working until
the source's first frame on `N` is opened. The app applies it only when the channel is the ratchet, `from` is the
organisation participant of an `ACTIVE` whistle, and `thread_did` is well formed and unused. It then, in one
transaction, drops the old sessions, starts a session to `N`, moves the organisation's messages, tombstones and
quote references to `N`, and points the participant at `N`. There is no notification and no acknowledgement of
its own: the source's first frame to `N` is the confirmation.

## Messages, receipts and the ratchet

Every message of a thread, both ways, is the body of a `navia-ratchet/1.0/msg` between the whistle DID and the
thread DID, inside the sealed-sender envelope. Only `open`, the accept, closes from the opener DID and the ratchet
`init` travel bare, and a receiver drops any other bare frame. The handshake is hybrid post-quantum (X25519 plus
ML-KEM-768). What the ratchet gives and where it stops is in [SECURITY.md](../../SECURITY.md); two limits matter
here:

- The source's messages written before the accept go out as pre-key messages with content, so their forward
  secrecy holds once the organisation side has deleted the one-time keys.
- The ratchet protects the wire and the mediator's queues, not the organisation's archive: the gateway holds the
  thread sealed under keys its operators hold. A compromised seat or vault reads the archive. It also hides no
  metadata.

`navia/1.0/delivered` receipts name message ids the receiver stored, sent over the same channel after the message
is persisted; there is deliberately no read receipt. The first message reaches the organisation as an ordinary
message to the thread DID, so its receipt comes from the thread DID. A receipt that arrives before the accept is
held in memory until the accept binds the thread DID. A whistle is never part of a backup.

### Contact verification

A person who scans the code of a contact they already chat with gets no second chat, and the contact is never told
who scanned. Every chat made from a code holds a 32-byte pair secret, minted with the code, sent as `pair` in the
INVITE-ACCEPT and kept with the chat; it leaves the chat only when the chat does. A chat is tagged only while it is kept
(active, not blocked, not hidden, not deleted) and this device has a ratchet session with the contact. The pair secret is
not a proof of identity: both phones hold it, and so does every backup of either.

After a restore a chat has no session until the contact answers, and it never gets one when the contact has moved to
another DID since the backup. Such a chat is neither tagged nor recognised, so a new code gives both people a chat of its
own; the old one stays as it is, and no verification mark is carried over. A code scanned after a restore while the contact
has yet to answer therefore makes a second chat beside one that would have come back by itself.

A chat whose restored side is the one that had moved comes back without a new code. A device that applies a contact's
`did-rebind` keeps the DID the contact left with the participant, one per chat, and with it the later of two times the
contact wrote: the `created_time` of the frame that carried the rebind and that of the last `init` taken from that DID. It
takes an `init` with reason `restored` from that DID when it was made after that time. The frame is authcrypted with the key
of that DID, which only the contact's phone and its backups from before the move hold. The chat goes back to that DID as
after any restore: the "restored on a new phone" line is always written and the verification mark always cleared, a blocked
chat stays blocked and the contact's devices follow. Nothing sent meanwhile goes out again: the device brings a new key,
and a new key is owed no history. It is refused while another chat or a group member holds that DID, and a DID kept this
way counts as held wherever a DID a peer chose has to be free. Every other frame from that DID
is dropped. Each device of an account decides for itself: one on a version that keeps no former DID, or one that the restored
backup did not list, stays on the DID the contact had moved to, and only a new invite brings it back.

- Tag: `HMAC-SHA256(pair, "nyx-known/3" 0 code_did 0 nonce)[0..6]`. A set is always 512 tags of 6 bytes (3072 bytes):
  the real tags shuffled in with random ones, so it tells neither how many chats the owner has nor whether it has any.
- QR and link codes: beside the KEM key the owner publishes the set as an open slot (`slot-put` with `open`, the code's
  lifetime). With `k = SHA256("nyx-known/3 locate" 0 code_did 0 nonce)` the slot id is `HMAC(k, "id")[0..16]` and the key
  `HMAC(k, "key")`; the blob is `n12 || AES-256-GCM(set) || tag16` with the id as AAD, unpadded base64url, 4134 characters.
  The scanner reads it with `slot-get {id}` (`slot {id, blob}` for an open slot, `gone` otherwise), opens it and matches
  locally. On a match it sends nothing: no AUTH, no INVITE.
- Word codes have no key slot to read: the INVITE-ACCEPT carries the set as `known` (3072 bytes, base64url) inside the
  ratchet. After the accept the requester matches, queues `contact-merge` in the old chat and folds the new chat into it
  without a prompt. `contact-merge` is `{did_new_self, did_new_peer, proof}` with
  `proof = HMAC(pair, "nyx-merge/1" 0 did_new_self 0 did_new_peer)`, sent from the control outbox; the receiver folds only
  on a valid proof and a chat of those DIDs.
- Verified in person: only a camera scan, by an explicit tap, marks the chat verified and sends `contact-confirm` with
  `proof = HMAC(key = nonce, "nyx-confirm/v1" || pair_fp || code_did)`. The receiver accepts it only for a code it still
  shows and never exported.

The vectors are `app/src/test/resources/contact_dedupe_fixture.json`, shared byte for byte with iOS and written by
`contact_dedupe_fixture_generator.py` beside it.

## Attachments

Photos, voice notes and documents use [the attachment protocol](attachments.md) with these rules:

- Every transfer is `relay`, over Tor to the onion relay, on the whistle's own isolation key, at most two at a
  time per account and only while the app is in the foreground. A request for a blob of a closed whistle is
  refused on the device.
- Source to organisation: `image`, `voice` and `file`, never `video`. Images are re-encoded to a long edge of
  exactly 2 048 px and cropped on the short edge to a multiple of 64 px, so dimensions identify neither screen
  nor sensor. A file is renamed `document.<ext>` unless the person keeps the name.
- Organisation to source: `image` only, always `padded_size` 2 097 152, downloaded only on the source's tap and
  shown view-only, with no save or share. A still goes through the isolated decoder. An animated image
  (`media_type` `image/gif`, `image/webp` or `image/apng`, at most 2 MiB, sanitized as in
  [the attachment protocol](attachments.md)) is accepted too and plays in the app process after the same
  structural rewrite. A source never sends one from the photo picker; it can send one as a file.
- What the organisation accepts comes from the accept's `features` and `attachments` (`receive` kinds,
  `max_bytes`), recorded as the thread's `whistle_features`. The attach controls are hidden, not disabled, while
  the record is unknown or the thread is not `ACTIVE`. The source sends no `features` of its own.
- The organisation reports what became of each descriptor with `navia-media/1.0/fetch-status` (`fetched`,
  `refused`, `expired`, `corrupt`), from the thread DID, once per descriptor. On `fetched` the source deletes
  the blob from the mediator, so its copy lives minutes instead of 30 days.
