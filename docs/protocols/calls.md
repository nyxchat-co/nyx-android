# Calls

> The wire format is specified in section 11. Calls of the [protocol specification](https://github.com/nyxchat-co/navia/blob/main/docs/protocol.md). This page covers what the Android app does with it.

One-to-one voice and video calls between two contacts. Media is WebRTC over a TURN relay only, signalling is
end-to-end encrypted DIDComm carried on a priority lane of the mediator, and a locked or killed phone rings from
a content-free push and asks for the PIN before it shows who is calling. Whistle DIDs and organisation accounts
can neither call nor be called.

Types are under `https://didcomm.org/`. Constants are `domain/call/CallConstants.kt`.

## Mediator control plane

All frames below are control frames from the socket DID to the mediator with the connection's `session` nonce
(a mismatch is NACK `stale_session`), on a connection whose session lists `call/2`.

- **Callable DIDs.** A DID advertises `call: true` and `call_auth`, the base64url verifier of the ring token its one
  peer rings with. The token is `callToken(ownDid, peerDid)` of Navia, the HKDF of the X25519 secret the two pairwise
  DIDs share, and `call_auth` is `callVerifier(ownDid, peerDid)`, its hash; the mediator stores the verifier and no
  peer DID. `call: false` clears it; blocking a contact re-advertises its DID that way, so the mediator refuses the
  relay before anything reaches the device, and the app drops any signal from a blocked contact anyway. A mailbox DID
  is off the main socket: its own link sends `navia/1.0/call-auth` with `call_auth` (the verifier, or `null` to clear it)
  after it authenticates and whenever its conversation turns ACTIVE, is blocked or is unblocked.
- **`navia/1.0/call-relay`** is the only way a call message travels. Body: `next` (the callee's pairwise DID),
  `auth` (the base64url ring token of the callee's DID, derived once per send; no caller DID travels), `ttl_s` (1 to 86 400), optional `wake: {"kind": "ring"}` (an `offer` only)
  and `json`, the inner JWE as `packNoForward` returned it, which the mediator never opens. The body is at most
  64 KiB. The mediator checks the session and the body, claims the message id against replays, applies
  rate limits, then authorises: `not_callable` when `next` does not resolve, is not callable, is a whistle DID,
  involves an organisation account, or when the hash of `auth` differs from the stored `call_auth`. One code
  covers all of those, so a caller learns nothing finer, and a caller that is not authorised never moves a counter
  another caller can observe. It then queues the entry on the callee's call stream and replies with an ACK.
- **The call lane.** The mediator delivers the call stream on the same socket ahead of the main stream, as
  `{delivery_id, lane: "call", age_ms, json}`. `age_ms` is the time the entry spent queued on the mediator's own
  clock; no client clock is ever sent. A frame with no `age_ms` cannot be shown to be fresh, so it is filed as a
  missed call and never rings. A ring's frame also has `ring_id` (16 lowercase hex), the id of its wake. Only a
  non-zero value of that shape on a main-socket call-lane frame counts. It ties frame to wake and authorises
  nothing. An entry past its TTL is never delivered. The app uses `lane` for routing
  only; what authorises a signal are the checks below. The stream holds at most 64 unexpired entries and is never
  refused for room: the heaviest sender loses its oldest entry first, keeping each sender's newest offer last.
- **TURN credentials.** `navia/1.0/ice-servers-request` gets `navia/1.0/ice-servers` with `ttl_s` 600,
  `ice_transport_policy: "relay"` and one entry of `turn:` and `turns:` URLs with a username and credential. At
  most 4 live credentials per account; `navia/1.0/ice-servers-release` frees one early. The client accepts only
  `turn:` and `turns:` URLs, refuses a grant whose `ice_transport_policy` is not `relay`, sets relay-only
  itself, keeps credentials in memory for the call,
  and refreshes at 480 s with an ICE restart. The mediator never logs a username or credential, and an operator
  kill switch stops minting.
- **Ring wake.** An offer with `wake.kind = "ring"` triggers one high-priority push with a 30 s TTL and no collapse
  key (see [push](push.md)). There is no ring token. Each ring relay gets a random 8-byte ring id, which the wake carries. A ring wake is sent at once when the
  callee has no live connection, or after 6 s if an online callee has not ACKed the offer. A ring is sent only if
  the callee DID is `ringable` (callable, `ring` in its wakes, not a whistle, no organisation account on either
  side). A mailbox DID (maximum anonymity) advertises nothing and holds no push registration, so its ring is a
  wake-log entry instead: the server appends the next tag of the mailbox's day to the wake log, under the same
  48 a day cap as message wakes. The tag is exactly a message tag, with no kind byte, so a wake-log hit may stand
  for a ring and the client finds out only when it dials its link and the call-lane offer arrives. The same
  6 s wait applies: a mailbox that ACKs the offer in time gets no tag.
- **Cancel wake.** The caller marks the `end` of an unanswered call `wake: {"kind": "cancel"}` (`wake` is absent,
  `ring` or `cancel`; anything else is `invalid`). A cancel takes the non-ring path and needs no ring mark. The
  caller sends it with every `end` of a call it placed, to each device that is not the one the call settled
  with. The mediator keeps one Valkey key per pushed ring, `ring id`, written when the offer is admitted
  (30 s) and set to sent when the ring wake is claimed (50 s). A cancel takes that key once: if the ring wake was
  sent and the callee has no live connection, it sends one ordinary message wake whose `kinds` carry `0x10` and the
  ring id, with the kinds already woken in the offline period (so a coalesced message wake is not lost). It sends
  nothing when the key is gone (no ring wake sent, the offer ACKed, another sender, older than 50 s), when the
  callee has no registration, or for a mailbox DID. A second cancel sends nothing, so the ring caps are enough. The
  starter of a group call cancels its rings the same way (see [group calls](group-calls.md), "Ring wake").
- **Limits.** Ring relays: 60 a minute per sender-recipient pair, 120 a minute per sender; ring wakes 600 an
  hour per recipient (over it the relay is queued and the wake suppressed, with no NACK, so callers learn
  nothing about others); any `call-relay` 1 200 a minute per account and 20 a second per socket;
  `ice-servers-request` 60 a minute and 600 an hour per account. Replay claims on `call-relay` last 24 hours.

## The call protocol `navia-call/1.0`

Each message is a plaintext DIDComm message (`id`, `type`, `from` our pairwise DID, `to` the peer's, `body`),
packed with `packNoForward` and sent only inside a `call-relay`. It arrives only on the call lane. A receiver acts
on it only when Navia reports it authenticated, `from` is the peer of an `ACTIVE` direct conversation and `to[0]`
our DID there, the contact is not blocked, and it came off the call lane; anything else is ACKed and dropped,
and any other type on the call lane never reaches the chat handlers. Every body has `call_id` (a lowercase UUID v4
from the caller) and `seq` (at least 1, increasing per sender per call). There are no timestamps, device
identifiers or display names. Call messages create no chat row, journal row or outbox entry and get no receipt. SDP
is at most 32 768 characters, an `ice` batch at most 16 candidates of 512 characters, and the inner message under
48 KiB, counted in UTF-8 bytes.

| Type | From | Body (besides `call_id`, `seq`) | `ttl_s` |
|---|---|---|---|
| `offer` | caller | `rev` 1, `media` (`["audio"]` or `["audio","video"]`), `sdp` with the relay candidates gathered so far | 86 400, with `wake` ring |
| `answer` | callee | `rev` (the offer or renegotiate it answers), `media`, `sdp` | 60 |
| `ice` | either | `ufrag`, `candidates` (`candidate`, `sdp_mid`, `sdp_m_line_index`), `complete` | 60 |
| `renegotiate` | either | `rev`, `reason` (`ice_restart` or `media`), `media`, `sdp` | 60 |
| `end` | either | `reason`: `hangup`, `cancelled`, `timeout`, `declined`, `busy`, `failed`, `glare`; `declined` and `busy` are read and no longer sent | 86 400 |
| `screen_share` | either | `sharing` (boolean, required) | 60 |
| `ringing` | reserved | v1 never sends it, because it would reveal that the callee's device is online | 60 |

Receivers are lenient where the platforms differ: an `end` with no `reason` reads as `hangup`, a missing `media`
as audio only, a candidate with no `sdp_mid` is accepted.

### State machine

`CallManager` is a pure state machine (events in, effects out) driven by `CallRuntime`; timers use the monotonic
clock. At most one call is non-terminal per device; a second valid offer becomes call waiting, with "Decline" and
"Answer" and nothing sent automatically. See "Several calls at once" below.

Caller: `IDLE`, `PREPARING` (mint `call_id`, request TURN, gather for at most 1.5 s), `OFFERED` (60 s ring timer),
`CONNECTING` (20 s), `ACTIVE`, `RECONNECTING`, `ENDED`. Callee: a ring wake without keys gives `PENDING_UNLOCK`
(a generic Telecom incoming call named "Nyx", in memory only), the PIN gives `UNLOCKING` then `FETCHING` (dial and AUTH
within 15 s, then drain the call lane within another 15 s), the first fresh offer gives `RINGING`, accepting gives `ACCEPTING` then
`CONNECTING`. With the session already usable and the keyguard unlocked, Answer skips the PIN.

On Android at a Tor level the wait for AUTH is 30 s, and the person's tap on Answer starts the Tor client while the PIN is
typed. Only the client starts: no port, no onion descriptor, no socket, key or database before the PIN, so the mediator hears
nothing, and there is no other route. A bridge that worked last time is tried first. A ring starts nothing, however often it
rings, nor does a headset or the system answering, which only brings the ring to the front. The client stops with the ring
(a decline, a cancel, the deadline, a lock, Back on the PIN pad), unless something else needs it. The first dial of the answered ring that fails is followed by
the next at once; those after it wait as always.

- **Freshness.** An offer rings only if it passes the checks above, its `call_id` is not in `call_seen`, and
  `age_ms < 50 000`; it rings until `receipt + (50 000 - age_ms)`. An offer with `age_ms` of 2 000 or more that would
  start a new ring from an idle device is held for 1 500 ms first: an `end` of the same call and peer that arrives in
  that time files it as a missed call with no ring, and anything else for the call waits and applies once it rings. The
  deadline does not move. An older valid offer is filed as a missed call with no ring. Once the person tapped Answer, the PIN pad and the offer it waits for
  have until 60 s, as long as the caller rings. After a ring wake, the local deadline is `receipt + max(10 s, 50 s - clamp(transit, 0, 40 s))`,
  with network time and the push's send time when both are known and 40 s otherwise (UnifiedPush names no send time). `call_seen` holds `sha256(call_id)` for 30 days, separately
  from the visible call log (kept 90 days). A seq seen before is dropped (each call keeps the last 256). An `end`
  for an unknown call is recorded so a later offer with that id does not ring.
- **Tying a wake to its frame.** The device ties the two by the ring id alone, never by time, and keeps what it knows of
  the last 64 ids in memory: a wake whose frame is unread, a frame read before its wake (that wake then rings nothing;
  kept 60 s), and a ring that is over, with its outcome (kept 24 h, the life of a queued offer). The id is noted before
  calls are told apart, so the wake of a second entry of one call rings nothing. A frame with no `ring_id` is tied to no
  wake: its freshness alone decides, and its wake rings as an unknown call.
- **Tying a push-woken ring to its offer.** The first drained offer that passes the checks is the call that rang. A
  decline or a missed ring made without keys is kept under the ids of its wakes; after the PIN, a drained offer with one
  of them is filed with that outcome, with no second notice, and does not ring. A `gcall-ring` may claim the ring that
  holds its id for a group call first (see [group calls](group-calls.md), "One ring on Android"): an offer that rings
  still takes it, one that is stale does not end it, and it goes on fetching for as long as the group call looks at it.
- **Whose Answer it is.** An Answer to a push-woken ring is given to the callers that rang as it was tapped. An offer or
  `gcall-ring` of any other ring id, or an offer without one, is not answered by it: it asks for its own. Once none of
  those callers still calls, the answer is withdrawn and the ring goes on for the rest (the PIN pad closes; the PIN
  already entered stays; a ring that was fetching sounds again, and says it was missed if it runs out). The first fresh
  offer drained takes the ring whoever sent it, so where another caller's offer is read first, the answered caller loses
  their Answer: the other rings and asks, and the answered one is the second caller when their offer comes. Glare keeps
  its own consent. A fetch that runs out gives up the callers the Answer was given to, with a missed-call notice; where a
  caller who rang since is still in time, the ring goes back to `PENDING_UNLOCK` for them until their own deadline and
  asks for its own Answer. A hang-up of an answered ring goes the same way, declining the callers that were answered and
  no others; a decline of a ring nobody answered declines all of it. A fetch that runs out otherwise ends the ring with the notice too, unless a group call claimed
  it, which then says what became of it. A group call that still rings from its start ends as missed as soon as a push-woken ring's Answer is
  taken. A 1:1 call is started only while the session is usable, so a lock that came while the
  person was asked about the IP address or the microphone stops it.
- **Ending a push-woken ring by a cancel.** The device keeps the ring ids of the wakes behind a generic ring that
  has no offer yet (`PENDING_UNLOCK` or `UNLOCKING`). A cancel wake removes its id; when none is left the ring ends
  as missed with one missed-call notice (Telecom call and ringtone end with it), and the outcome is remembered as at the
  deadline, so the offer drained after the PIN is filed missed without a second notice. A cancel in `FETCHING`,
  `RINGING` or after the ring ended changes nothing on the screen: the lane's `end` decides. The one exception is a
  fetch whose answered callers have all given up while another rings on: it goes back to `PENDING_UNLOCK` (see "Whose
  Answer it is"). A cancelled id is kept 24 h:
  its wake does not ring (a cancel that overtook its ring, or a provider replay), and its offer, read later, is filed
  missed and never rings or adopts the ring, with a missed-call notice unless the person was told already (the ring ran
  out, or the cancel ended it). An offer held for the 1.5 s is filed the same way only by the cancel of its own id.
  The cancel path reads no database, Navia or other PIN-gated store.
- **Several calls at once.** A caller learns nothing from a person who is on another call: what goes out is what goes out from a phone that is
  off or not answered, which is nothing, and the caller's own 60 s end the call. An offer that comes during a group call is filed as a missed
  call with its notice; so is a third one beside a call and a waiting one. "Decline" of the waiting call sends nothing (see "A declined call" below), and no `busy` is ever sent.
  "Answer" ends the current call as a hang-up, or as a decline if it only rang, and answers the waiting one with audio, whatever the current
  one showed and the waiting one asked for. It needs what any answer needs, the PIN on a locked phone, the IP warning where there is one and
  the microphone, and the current call goes on until all of it is there. Every call starts unmuted, the second one too, answered from the
  card or rung after the first; only after glare does the person's mute stay, as theirs is still the same call. A push-woken ring that holds no offer yet stands for every wake
  that came while it rang. It lasts until the latest deadline of the wakes that are still open, each counted from that wake's own arrival. A
  cancel closes its wake, and so does an offer that is read and does not ring (stale, ended or one ring too many, or dropped before the
  call takes it: no chat for the pair, another device of the caller has the call, a failed check), which closes the wake
  of its own `ring_id` and no other. The ring ends only when its last open wake is closed. A real caller's frame that is dropped so, or does
  not unpack, ends it with the missed-call notification, and one dropped before its wake leaves that wake to ring to its deadline; a blocked
  contact's ends it with none.
  An offer that does not ring and whose id the ring does not hold is filed with its notice and changes nothing about the
  ring, answered or not.
- **Glare.** When an offer from peer P arrives while our own call to P is `PREPARING` or `OFFERED`, the lower
  `call_id` wins. The loser sends `end{glare}` and answers the winning offer at once, because its user already chose
  to call this peer. Renegotiation uses WebRTC perfect negotiation: the original callee is polite and rolls back,
  the caller ignores a colliding offer. This holds too for a peer whose call the person declined: a fresh offer of theirs, read while we
  call them back, is settled by `call_id` and not filed by that decline. So is one that was read before the call back and filed or declined,
  while it may still be answered: where theirs wins, the call back answers it and nothing of ours goes out.
- **Reconnection.** ICE `disconnected` for 3 s, ICE `failed` or a default-network change starts an ICE restart
  (`renegotiate{ice_restart}`); giving up takes 30 s without a connection or 3 restarts in 60 s, with `end{failed}`.
  A fresh offer from the same peer during a call ends the old call as failed and rings the new one; where no answer had gone out
  yet, no `end` goes with it. After a process
  death, an unfinished call becomes `FAILED`, and a best-effort `end{failed}` is sent if it is under 2 minutes old and we placed it or it
  had connected; the caller of one that only rang here is told nothing.
- **What the callee withholds.** Before accepting, the callee sends no answer, no `ice`, no `ringing`, no TURN
  request, creates no PeerConnection and opens neither microphone nor camera, so nothing is gathered and the TURN
  provider learns nothing. More than 3 rings from the same peer in 2 minutes become silent missed calls.
- **A declined call.** The caller is told nothing: an incoming call sends no `end` until its `answer` has gone out, whatever ended
  its ring. So it is for "Decline" on a named or a generic ring and on the waiting card, for "Answer" to a waiting call over a ringing
  one, for a hang-up after "Answer" while the answer is still being made and for a refusal from a car or a headset, at every level,
  locked or not. The call log says declined. The caller rings its 60 s and reads "No answer", and its `end{timeout}` changes nothing
  here. Until the ring's deadline, 60 s once "Answer" was tapped, the callee keeps a declined offer it has read, with the caller's
  candidates, in memory: a call back
  meets it (see "Glare"), the same offer and its wake ring nothing and post no notice, and a mailbox link stays open as long as for
  a missed ring. One offer is kept per chat and four in all, the oldest going first; a newer offer of the chat takes its
  place, a lock or a closed session drops them, and nothing is kept of a decline made on a locked app. `end{declined}` is still read, for a peer that sends it. A call that fails after "Answer"
  was tapped and before the relay has taken the answer is filed as failed here, and the caller is told nothing either; only a
  hang-up of the person sends its `end` then. No candidate follows an answer the relay has not acknowledged. A decline is
  not told to the caller or to a group; the person's own other devices may be told (see "Handled on another device"). The
  server that carries the connection may still infer it from when the phone goes offline.
- **Video.** The camera never turns on because of a remote message. Turning it off or on is `track.setEnabled`;
  upgrading an audio call is a `renegotiate{media}` and the other side answers `recvonly` until its own user
  turns the camera on.

### Handled on another device

A ring that the person declines, or a group call they join, on one device of theirs stops ringing on the others. The word goes
between their own devices only, as a `sync` item `{t: "sent", conv, inner}` over the link pair (`docs/protocols/sync.md`):
`conv` is the group id, or the id of the direct chat, and `inner` is `{id, type, body, created_time}` with type
`https://didcomm.org/navia/1.0/gcall-handled`, a new id per word, and `body` a JSON string. A group call's body is
`{"group_id", "call_id", "how": "joined" | "declined"}`, a 1:1 call's `{"call_id", "how": "declined"}`: a 1:1 call that is
answered stops the other devices by its caller's `end{elsewhere}`. A reader takes `body` as a string or an object, needs a
`call_id` and one of the two `how`, and drops a word with an empty `group_id`. An app of 1.0 drops a `sent` item of a type it
does not know.

- **Who tells.** A 1:1 call: "Decline" on a named or generic ring and on the waiting card, "Answer" to a waiting call over one
  that still rings, a hang-up or a refusal from a car or a headset after "Answer" while the answer is still being made, and a
  "Decline" of a ring with no offer yet, told once that offer is read, the app open. Nothing else:
  no answer, hang-up of a connected call, timeout, busy, erase or end by the system. A group call: "Decline" of either ring
  (the generic one's once its `gcall-ring` is read) and the first time the device joins a call it did not start.
- **When nothing is told.** The word is queued only while the app is unlocked, the level is Standard as the person chose it
  with no change of it under way, neither our DID of the chat nor this device's own DID under it is a mailbox (a DID that
  cannot be told is one), and the call began at most 45 s ago. At Tor and Maximum no frame of its own follows a ring, so the
  other devices ring on. While Tor is in use every pass of the outbox drops a
  queued word before it sends anything, and a pass whose drop fails sends nothing.
- **The main device** applies a linked device's word and queues it, as it came, for every other linked device, never for the
  sender, under the same level and mailbox rules and with no age limit.
- **The receiver** takes it from the link pair of a device of its own only, for a chat it holds: with a `group_id` a group
  chat of that id, without one a direct chat. It sends nothing to the caller and tells nothing back. A 1:1 ring here ends as
  declined with no notice, a waiting call is filed as declined, and a call that was answered or is being answered here, or is
  in another chat, goes on. Heard before the offer is read, the offer rings nothing and is filed as declined, unless the
  person answered its ring here or is calling that peer, where glare decides. The declined offer and the caller's candidates
  are kept as after a decline here. A word holds for the call of its id in its chat or group only. Where an Answer here is on
  its way, the word waits, and holds if that Answer is taken back. A group call rings and is noticed no more, whether the word comes before or after its
  start and `gcall-ring`; a ring the person answered here goes on.
- **The missed-call notice** of a 1:1 call is taken back once every call it was posted for was handled elsewhere. It stays
  where it is also for a call that was never read, and where it stood before this run of the app. On the desktop, what was
  posted before the window came to the front is counted no more. A group call's notice is its
  own and goes with the word.

## Media

- WebRTC is libwebrtc through `io.github.webrtc-sdk:android-prefixed` (package `livekit.org.webrtc`), isolated in
  `data/call/webrtc`. It writes nothing to the system log in any build, in a one-to-one or a group call: libwebrtc is
  never given a logger, because with one at any severity it prints candidates and addresses. A LiveKit version whose own
  set-up cannot be skipped does it by itself, with its logger, and leaves a `navia.err` with `op` 2 in the diagnostic log.
- ICE servers are the `turn:` and `turns:` URLs only, never STUN; `iceTransportsType = RELAY`, max-bundle,
  rtcp-mux required, Unified Plan, no candidate pool, continual gathering for network handover, secure TLS policy.
- Codecs: Opus for audio, VP8 only for video, set on the transceivers with a factory that registers nothing else.
  Decoders are software; hardware encoders are allowed because an encoder processes only local input. A constant
  codec set also keeps the SDP from fingerprinting the device.
- Half-trickle: a description is sent when gathering completes or 1.5 s after `setLocalDescription`, with the relay
  candidates so far; later candidates go in `ice` batches flushed 250 ms after the first or at 16.
- Relay-only is enforced in depth. The sender removes any candidate that is not `typ relay` and blanks each relay
  candidate's related address to `0.0.0.0 rport 0`. The receiver removes non-relay `a=candidate` lines from the
  remote SDP and from `ice`. After the call is active and after each ICE restart a `getStats` guard requires the
  selected local candidate to be `relay` from our own allocation (otherwise `end{failed}`, which protects our IP),
  and the remote to be `relay` or a `prflx` matching a signalled relay address, re-checked after 2 s.
- Media is DTLS-SRTP with AES-GCM suites; fingerprints are authenticated by the signalling envelope.

## Screen sharing

The desktop app shares a screen or one window; the phones only view it.

- **Sending.** The call library replaces the camera picture with the screen on the call's one video sender, with no
  renegotiation (`PeerLink.setScreenShare`), and puts the camera back when the share stops. In an audio call the call
  first becomes a video call by renegotiation with the camera off. Once the library confirms, the sharer sends
  `screen_share {sharing: true}`; when the share stops, ends on its own (the window closed) or the capture fails after
  it began, `{sharing: false}`. A capture that cannot start sends nothing and leaves the call as it was.
- **Viewing.** While the peer's `sharing` is true the remote picture is drawn whole (aspect fit) and can be zoomed by
  pinch, wheel or double tap; the message changes no description and is dropped like any call message on a seq seen before.
- **Never Nyx.** A share of a window shows only that window. For a whole screen the Nyx window is kept out of the picture
  per system: Windows sets `WDA_EXCLUDEFROMCAPTURE` on every Nyx window (Windows 10 2004 and later; an older build hides
  the window instead); macOS 12 and 13 leave the own process out of the capture, and from macOS 14 the window hides; on
  Linux the window hides. A hidden window leaves a small always-on-top stop window, excluded from the capture where the
  system allows. The picker never offers a window titled like Nyx.

## On the device

- Telecom is `core-telecom` in self-managed mode; a foreground service of types `phoneCall` and `microphone`
  (`CallService`) runs during a call, and `CallActivity` shows over the lock screen with its own PIN step. The call
  surface shows the caller only when the session is usable and the keyguard is unlocked; otherwise the ring is
  generic. A Telecom answer from a car or a headset on a locked device is refused and the full-screen ring is
  raised again so the person reaches the PIN.
  That PIN step offers Nyx's own fingerprint where it is on, and only while the phone's own lock is off: on a locked phone it
  takes the PIN alone, and once that lock goes the fingerprint appears and its prompt is raised once. It follows the rules of
  the login screen: the first-PIN rule, the PIN lockout and the invalidated key. It never enrols one; the login screen does at
  its next PIN. A PIN step that has gone opens nothing.
- A window swiped away ends no ring and no call; both go on in the service's notification, and the caller is told
  nothing. Where the system kills the app for that swipe, it makes a new service under the old notification, and that
  service takes it down (`CallService.onTaskRemoved`).
- A one-to-one call that was answered here while Nyx was closed or locked, and connected, opens the chat with that person when it ends, as a
  group call opens its group's (`docs/protocols/group-calls.md`), and behind the same lock: for a hidden, blocked or deleted chat it is the
  chat list, a phone locked meanwhile shows nothing until it is unlocked, a second caller's ring comes first, and after any other ring, with another
  app in front or with Nyx opened in the meantime the person stays where they were.
- No path answers a call before the app may use the microphone. Answer on the notification, the PIN after it and a
  headset leave the ring going on the named screen, whose own Answer asks for the permission, after the device is
  unlocked, as the system's question cannot show over the keyguard. A refusal is told on that screen, with a way to the
  app's settings once the system no longer asks.
- The Telecom call is registered without hold, so a cellular call the person answers ends the Nyx call, one-to-one or
  group, with an ordinary hang-up. A one-to-one ring that Telecom ends so is filed as missed and nothing goes to the caller, who rings on;
  on Android only a disconnect with the cause `REJECTED`, the person's own refusal on a car or a headset, declines, and only 2 s or
  more after the call was added, with the audio mode quiet or ringing (no phone call and no other app's call). Any other such end
  is filed as missed.
- A second caller shows as a card at the top of the call screen that says "Incoming call" and names nobody, with Answer and
  Decline, also for a muted chat. It lies over the picture in a video call. It makes no sound and does not vibrate. It goes when the caller gives up, at the
  offer's deadline (60 s once its Answer was tapped), or when the first call ends, after which the second rings on the same screen. A PIN pad
  that its Answer brought up stays when the first call ends, and the PIN answers; a phone unlocked by then rings them by name and takes that
  tap back. Back on any PIN pad takes the Answer back, and the ring goes on ringing in its window. While the first call only rings, the card
  shows on an unlocked phone; on a locked one the PIN is the first ring's. Picture-in-picture has no card, and with the call screen
  closed or the phone at the ear nothing tells of the second caller but the missed-call notice after it.
  On Android a group call can be joined over a 1:1 ring. While it is on, the ongoing notification stays the group call's and that ring
  neither shows in a notification nor sounds; it comes back if the group call is left while it still rings. A group ring that still
  stands when a call, of either kind, is on turns silent, and sounds again once no call is, unless Do Not Disturb came on meanwhile.
- The screen stays on while the call window shows a picture of either side.
- While the app is open on an unlocked phone, the first raise of a new ring that sounds opens `CallActivity` directly; the
  notification answers calls only from outside the app. A group call's ring opens its own screen by the same rule. A ring of a muted chat or under Do Not Disturb stays a notification.
- The first raise of a ring that sounds turns a sleeping screen on with a short wake lock. The full-screen intent
  does that by itself, but some OEM builds (ColorOS) lower a high-importance channel to default for apps whose
  banners are off, and SystemUI then drops the intent as not important enough. The wake lock is taken only for a ring
  that sounds, so a ring posted on the silent channel does not take it. The one exception is the generic push ring of
  a chat muted for a time, which sounds, and so wakes the screen, until the offer is unpacked (see below).
- On such a build the ring reaches the call screen only by starting it itself, which the system allows a background
  app only with "Display over other apps". The app declares that permission and asks for it only through the Settings
  row and the one-time sheet described below; where the user has granted it, the first raise of a new ring that sounds
  on a locked or dark device opens `CallActivity` directly, unless the user turned off full-screen notifications for the
  app (Android 14 and later). A push ring and the offer it turns into are one ring. Without the permission the ring
  stays a notification. ColorOS 17 refuses that start even with the permission, and tells the app nothing, so on such a phone
  the ring is a notification on the lock screen at best. The start is still tried there, but the ring does not wait for it: over
  the lock screen the first post is the loud one with its full-screen intent. Elsewhere the ring is quiet for the 1.5 s its
  screen may take to show. A group call's ring follows the same rule. ColorOS keeps a list of apps: one that is not on it, as Nyx, starts
  with its banner, lock screen, sound and vibration off, whatever its channels say, and only the person can turn them on.
- On such a phone the app rings itself, one-to-one and group: `CallRinger` plays the ringtone and vibrates from the call service, by the
  ringer switch, and goes on as it is while a call screen comes and goes. The notification is then on `calls_incoming_silent`, with its
  full-screen intent, so there is one ring also where the person turned its sound on. Where the service may not start, the notification
  is the loud one, as on other phones, and so it is once the person turned off the ring's channel or its sound. A mute and Do Not Disturb
  hold for this ring as for any other.
- A loud ring is posted once, however often it is raised: Android 15 and later mute a second post that comes soon after, and stop the
  sound of the first with it.
- On OPPO, OnePlus and Realme phones without the permission, Settings (Privacy) has a "Show calls on the lock screen"
  row that opens the system screen, and the first missed call puts up a one-time sheet that asks for the same, never
  during a call, under Do Not Disturb, while a call rings or behind the app lock. The pending offer and the sheet are
  remembered in the no-backup directory (`LockScreenCallsOffer`).
- A ring that a locked ColorOS phone kept off its lock screen is noticed by its effect, as no app can read those switches: it rang aloud
  for 3 s and no call screen came up (`HiddenRings`). It does not count under Do Not Disturb, from a muted chat or one known to be hidden,
  on a phone that was or got unlocked, or while full-screen calls are off for the app. Only that it happened is kept, in the same no-backup
  directory, with no time, caller or chat, and an erase takes it. The same sheet then comes once more, after the PIN and with no call on,
  names the switches (Lock screen, Banner, Ring, Vibrate) and opens the app's notification settings, where they are; from then on the
  Settings row says and opens the same.
- The call signals go out one at a time, and an `end` on a lane of its own, so a hang-up during "Calling…" goes out at
  once (`CallSendLanes`). An `end` never overtakes a signal of its own call, as the mediator refuses a non-ring relay
  before the callee took the ring and the offer would then ring with its `end` lost: the send of that call still going
  out is cancelled and awaited first, and what is still queued for it is dropped. A frame already written stays ahead of
  the `end` on the same socket. The answer to a ring is the exception: the `end` behind it waits up to 5 s for the relay's
  word, and goes unless the answer never left or was refused, so that a caller whose answer never got there is told nothing.
  The `end` of a call that had connected does not wait.
- A ring wake in the foreground with a usable session and no offer redials after 5 s. During an engaged call the
  app may redial in the background, under the foreground service; outside a call nothing dials in the background.
- Do Not Disturb and a chat mute are absolute: nothing makes a sound through them, whatever exceptions the user
  allowed in the system settings ("calls from anyone", "repeat callers"). A ring sounds only when the chat is not
  muted, always or for a time not yet over, and the system interruption filter is `ALL`. Any other ring is posted on
  the silent channel `calls_incoming_silent` (high importance, no sound, no vibration), which keeps the heads-up and
  the full-screen intent, so the call screen still shows and the call can be answered; `setSilent` is not used for
  it, as it drops both. A ring that already sounds when the offer shows the chat is muted (the generic push ring
  sounds until the offer is unpacked) is cancelled and posted again on the silent channel, and the app's own
  `CallRinger` stops. A missed call from a muted chat posts no notification and keeps its call-log entry. Message
  and missed-call notifications are posted silent under any filter but `ALL`. An
  DID of a chat that is muted at all (always or for a time) or hidden advertises `call` and `call_auth` but no `ring`
  wake, so no ring push is sent for it. The DID is advertised again when the chat starts or stops ringing, at the
  end of a timed mute while the app runs, and in the pass on connect. The mediator therefore sees `ring` leave and
  return; it cannot tell a mute from a hide.
- On iOS an unmuted incoming call is reported to the system call UI in the foreground as well as the background, so
  the system's Focus decides whether it rings; the app has no in-app ringer. A call whose chat is muted (always, or
  a timed mute not yet over) is never reported to the system call UI: it stays on the in-app screen, answerable and
  silent, and while the app is not active it shows only as one silent, passive, generic "Incoming call"
  notification; a muted chat posts no missed-call notification and keeps its call-log entry. A chat muted for a
  time still rings while the app is in the background or closed: PushKit requires the CallKit report before the
  chat is known, and no per-DID timed-mute attribute is advertised, as that would leak to the mediator.
- When the app lock fires during a call, the session is deferred while the call is engaged. After a
  group call it is deferred until the room is closed and the end is written down and tried once, 5 s at most.
- Rows go in `calls` and `call_seen` of the database; neither table is exported in a backup.

## Privacy

Calls work at every privacy level. A main account on the onion listener (Medium and Maximum) lists `call/2` and
`ice-servers/1` and is offered calls like any other; signals and TURN requests stay on its Tor socket, and only the
call's media goes out from the phone's own address to the Nyx call relay, which sees that IP address and can link it
to the account or mailbox and the contact. The other peer never sees it (relay-only). The level never changes for a call,
so nothing is restored or withdrawn afterwards. The app warns, once per call and on both sides, when our DID in the chat
is a mailbox or the device uses Tor (read fresh at each decision); the confirmation is held in memory, consumed by that call,
and no TURN request or call signal leaves before it. A call link is held only for a mailbox DID, never for a main DID.
On a linked device "our DID in the chat", here and wherever a call is sent, is the one the device made under the chat's
own: every signal and TURN request of the call goes from it, and where it is a mailbox, on its link alone. At Maximum,
its own or the main device's where that is higher, a linked device takes part in a call only from a mailbox of its own,
as the ring token it holds for a chat is the one the main device uses from that chat's mailbox. In a chat where its DID is no mailbox it offers no call, places, rings and
answers none and sends nothing of one, and a DID or a level it cannot tell counts as no mailbox. The account's other
devices ring. A call that arrives on such a DID is not noted as a missed one either, and the DID is advertised as none to
ring; a level the main device tells that changes this advertises the DIDs again. A group call is the same: such a DID is no
seat, so a start or a join there says the device is not ready. A group call already joined goes on, also when the group's DID of
the account moves during it.
The one exception is a second caller answered during a call: where the call that is on was placed or answered with that
confirmation and neither chat is a mailbox, it is not asked again, also after a lock since. The relay then links the main
account to a second contact without a new warning. A call answered that way is no confirmation of its own, so a third
caller is asked.

When a push-woken ring is answered on Android at a Tor level, the warning comes at once after the PIN, before the offer or the group
call is read, and the call is answered or joined as soon as it is. That confirmation is for this ring: a lock after it takes it
back, it does not outlive the ring, and an offer that takes a ring which was a group call's asks again. Refusing it declines. A
mailbox chat on a lower level shows the warning on the named ring, since only the offer tells. The media library is loaded while the
call is fetched. Nothing goes to the room of a group call ahead of its join: a circuit built early would show the mediator when this
phone read the start, and whether it joined.

The mediator sees that an account relayed a call signal to a DID, its size, and the ring and TURN requests. The
TURN provider sees both peers' public IP addresses and ports, that two allocations relay to each other, start and
end times and byte counts, and that every allocation is a Nyx call; it never sees content, DIDs or accounts. A push
provider can tell a ring wake by its TTL, never who is calling. Content is DTLS-SRTP end to end.
