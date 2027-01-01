# Group calls

Audio and video calls in a group chat, through a forwarding server (an SFU) that never holds a media key. This page
covers what the Android app does; the iOS app follows the same wire. The 1:1 calls of [calls.md](calls.md) are unchanged.

Types are under `https://didcomm.org/`. Constants are `domain/gcall/GroupCallModels.kt` (`GroupCallRules`).

## What travels where

- The mediator carries two things: a pay-gated `gcall-open` from the starter, and one ordinary group message,
  `gcall-start`. Joining is an anonymous HTTP request. Join, leave, mute, keys and the participant list never touch the mediator.
- The SFU (LiveKit) carries media and the key messages between participants, and nothing else. It never receives a
  DID, an account, a name, a group id or a media key.
- A start is an ordinary group message: the same wake, the same mute and Do Not Disturb rules. On Android the start's own
  wake rings, in front of the app or behind it; a phone whose app is closed is woken by a ring wake (see "Ring wake"). Either rings for a group of at most 8 members and a start younger than 45 s,
  in the shape of a 1:1 ring that names nobody (see "Ring"). A muted chat, a hidden one, Do Not Disturb and another call on never ring, and the starter's own
  devices never do. The ring stops on Join, on Decline (which tells the group nothing), on the call's end, when the app locks,
  when its room is found empty (see "Ring"), and at 45 s. A Join while the app is locked asks for the PIN first, and the chat's
  banner joins after it. A ring wake is cancelled when the call ends while it can still ring (see "Ring wake").

## Mediator

All of this is on a connection whose session lists `gcall/1`. A whistle's session never does.

- **`navia/1.0/gcall-open`** (control frame, socket DID to mediator): `{session, did, room, room_auth}`. `did` is our group
  DID (the socket's own, or the mailbox's own link for a mailbox DID); `room` is 32 hex characters and `room_auth` the
  base64url of `SHA-256("navia/gcall-verifier/1" || join_token)`. `payment_required` funds our own DID with a `room` mark and
  sends once more; a starter with no token to spend is refused with the paywall of a 1:1 call. The same room and verifier
  sent again is ACKed again; `replayed` means the first attempt went through. A free account can join a room but not open one.
- **`POST /gcall/join`** (public, no authentication, never on a socket): `{room, auth, pid}` where `auth` is the base64url
  join token. The answer is `{sfu, token, ice_servers, ice_transport_policy: "relay", ttl_s}`. A miss of any kind is one 404.
  The app takes the answer only whole, with the policy `relay` and a `wss://` address. At the Tor levels the request goes
  to the mediator's onion listener, otherwise to the pinned clearnet origin, with the blob client's rules.
- **`POST /gcall/peek`** (public, no authentication, same listeners and rules as a join): `{room, auth}`, the join's proof without
  a pid. The answer is `{n}`, how many are in the room now; a room that is gone or expired is the 404 of a bad proof,
  `{"error":"not_found"}`, which the app takes as unknown but for a ring ("Ring"). It names nobody, and it is the same
  proof a join already gives, so it tells the asker nothing it could not learn by joining.

## Ring wake

A message wake shows a notification and cannot ring, so the starter rings each member as a 1:1 call does. Once a member's `gcall-start`
is ACKed, the starter sends that DID a `call-relay` with `wake: {"kind": "ring"}`, `ttl_s` = `max(0, 45 - age)` with the age of
the start in whole seconds, and as `json` a direct pack (no ratchet) of a `gcall-ring` with the body `{group_id, call_id}` from the
starter's seat DID (see "Seats"): the root group DID on the main device, and on a linked one, which holds no key of the root, the
device's own DID, which a receiver leads back to the member by the member's device list. Only for a group of at most 8 members, a start
queued less than 45 s ago, a call that has not ended here, never to a DID whose root is ours and never from a mailbox DID. One
attempt: `not_callable` ends it, `payment_required` funds the DID's `ring` mark and sends once more.

An Android starter lets each ring wait 0 to 3 s, drawn at random for each member, so the phones are not woken at one moment, which would
show the push service that they belong together. The start itself does not wait, and the time counts against the 45 s. A call that ends
first rings nobody. One that ends within the 45 s cancels each ring the mediator took, after a wait of the same kind and unless a later call
of the group is live by then, one whose start came after this one's or from up to 3 s before it, whose ring the mediator
may hold under the same token; an older call still open here says nothing, as its end may never have come. A ring whose answer was lost counts as taken. The cancel is a `call-relay` with
`wake: {"kind": "cancel"}`, the same `auth`, `ttl_s` 60 and as `json` a direct pack of a `gcall-end`. The mediator pushes a cancel only for
a ring whose wake went out and whose `gcall-ring` is still unread, always as a message wake and never as a VoIP push (see
[calls](calls.md), "Cancel wake"). The frame is for no one: an app that reads a `gcall-end` on the call lane ACKs and drops it, and the end that
counts is the group frame. Without a connection or an answer the same frame goes again under the same id while the 45 s last and no later call is
live; a refusal ends it. A session held for the end of the call is held for the cancels too, within the same 5 s.

`auth` is the ring token of the DID: HKDF-SHA256 of the ring key that DID handed us, empty salt, info `navia/gcall-ring/2`
followed by the DID, 32 bytes. A DID that handed us no key is not rung. A member's key reaches a linked device quietly, behind a frame
of that member to it, so a call such a device starts may ring only some members. The ring key is 32 random bytes and an `n`
(`max(the start of the hour in ms, previous n + 1)`) that a phone makes for each group DID it advertises (the root on the main device, its own on a linked
one), never a mailbox DID. It goes in a quiet `gcall-ring-key`, from a linked device a `gcall-ring-key-device`, to every DID a start
would fan out to, only in a group of at most 8 members, and is made again when a DID it went to leaves the roster, so a member who left cannot ring. Android makes none for a larger group, and keeps it when a member only moved to
another DID. A receiver keeps it per group and DID, only from a member that has not
left, only a 32-byte key and only over a lower `n`, and takes an `n` more than 24 hours above its clock as
exactly 24 hours above it, the later of two such keys staying, so a phone whose clock was once far ahead, which numbers on from
there, can still be rung. A key it kept with a higher `n` than that gives way to the next one. The first key it takes from a member it had sent its own makes it send its own once more,
since an app older than 1.0.2 dropped it. A later key sends nothing, or a member could send one after another to see when the phone is in use. A
member that set Nyx up anew under the same DID is sent the key again over its new session, and one whose session was made in a call's
room once the pair is released (see "Sessions made in the room"), the key marked unsent in the write that made the session. It forgets the key of a DID that leaves the roster; keys are never part of a
backup. A refused key frame is owed again. Where a linked device was ever listed under its root, the main device keeps its key and
raises the `n` to a day past the hour, so that a member which filed another device's key under that root takes the main device's
again: first within five days of the first look, then five to nine days after the last, drawn for each group. The account raises at
most one group in 24 hours, of those due the one that has waited longest, and the others draw a new time and keep their place. A
new key made for a member or a device that left waits for none of this. The first key of a group on a phone is numbered
`the start of the hour + 24 hours + 1 ms`, above what a member may hold from before a restore. A linked device owes
the same key to a member again five to nine days after it queued it. These frames too go only behind another. A phone advertises its group DID as callable with `call_auth` = `SHA-256("navia/call-verifier/1" || token)` and `ring` beside the
message wake while it has a key and the group has at most 8 members, is not muted (for good or for now) and not hidden. Else Android
advertises `call: false`, and iOS leaves out `ring` alone. A ring with a key the DID has already replaced is `not_callable`, a missed ring
and never a wrong one. Android up to 1.0.1 hands out no key, so a ring to it is never sent, and drops a `gcall-ring`. At Maximum the
key is taken back and the DID says `call: false`; below it a new key goes out.

A linked phone or tablet is rung as a phone is, with a key of its own under its own DID. A desktop has no push, so it makes none and
is rung by no one. The frame has a type of its own because an app up to 1.0.2 files a linked device's frame under its person, and a
`gcall-ring-key` from one would replace the phone's key there; such an app drops the new type and rings no linked device. A receiver
files the key under the device the frame came from and drops one that came from no linked device. The plain type is the main
device's alone: one that a linked device sent is dropped. As every quiet frame it goes only
behind a frame the linked device sends that member, so a member who has heard nothing from a linked device cannot ring it yet. The key
goes to no device of the account that made it, and a starter rings no DID of its own root, so nobody is rung for their own call. Each
listed device of a member that handed over a key is rung, after a wait of its own, and an answer or a decline on one of them stops the
others at the Standard level ([calls](calls.md), "Handled on another device"). Each rung DID needs its own `ring` mark for the month,
shared by all who call it: a member who links devices costs one mark for the phone and one for each linked phone or tablet, at most
five, so a group of 8 costs a starter's side at most 35 marks a month.

On iOS the VoIP push is the ring of a 1:1 call until the call lane says otherwise. The generic CallKit call is reported, and a
`gcall-ring` takes over the one that holds the `ring_id` of its frame, unless a later push of another caller shares that ring or
it already holds a 1:1 offer. It takes nothing over when it is not addressed to us in that group, the chat is muted or hidden, the
call was turned down or joined here, or another group ring from a push is up. For a call that already rang here it takes an
answered ring alone, and the call is joined, which withdraws a missed-call notice left for it. It rings as "Group call" once a
start of the call from the member that rang is known, unless the call is ours, it is older than 45 s (an answered ring is not
dropped for its age), the group has more than 8 members, or another call is on. In all of those cases, and when the start does not
come in time, the call is ended at once. Do Not Disturb filters the report itself. Answer joins, Decline stops the ring and tells the group nothing,
and the ring stops on the call's end and at 45 s. A locked app rings as for a 1:1 call: nothing is read until Answer and the PIN,
and the call then joins. A `gcall-ring` read after its push ring was over takes nothing over. A declined one brings no
notification and its start never rings; one nobody answered leaves the start's notification with no ring, though a new push of the
call still rings; after one that was answered, whose call did not come in time, the start rings by its own rule. Answering a 1:1
ring that waited for the PIN or its offer ends a group ring that still sounds, as missed; an answered one goes on.

Both apps wait for the start in the same way. The ring overtakes the mediator's queue and the start is its newest message, so the wait is
10 s from where the queue is drained, and starts again when the queue moves. It lasts 45 s at most, from the ring's sending, or from the
takeover once the person answered.

### One ring on Android

On Android the ring wake is the generic ring of a 1:1 call until the call lane says otherwise. A `gcall-ring`, which is ACKed as it is read,
claims the generic ring that holds the `ring_id` of its frame (see [calls](calls.md), "Tying a wake to its frame"); read before its wake, it
makes that wake ring nothing. One that rings nothing (not for us, a chat that sends no wake, or a second one of its call) closes its own id
alone, and one without a `ring_id` does nothing. A cancelled id claims no ring that still stands for another caller, and the `gcall-ring` of a
declined one brings no notification. A 1:1 offer still takes a claimed ring, and the group call then ends
nothing. The wait for the start counts only while the app is unlocked, and the ring goes on through an app lock. The PIN on the call screen
registers every message handler, so the start is read in a process where nothing but that screen was opened. Tor starts at the tap on
Answer and the wait for the connection is 30 s over it, both as for a 1:1 call. The start of a call that is not claimed yet waits up to 10 s beside a generic ring, and 1.5 s after one that ended with no call to explain it.
Neither holds up the lane it came on.

| The generic ring | The call | What the person gets |
|---|---|---|
| Rings | Live and younger than 45 s | The group call's own ring in its place |
| Answered | Live | It joins, once the PIN is in and, at the Tor levels, the IP sheet that comes right after it is confirmed. With the start alone it rings after the 10 s |
| Answered, and it ended before the call was read, less than 60 s ago | Live | With its `gcall-ring`: the room is peeked, and it joins with someone in it, shows the plain notification when empty, and rings when the peek does not come back within 1.5 s or the app is not in front. With the start alone it rings, however old it is |
| Declined | Any | Nothing more |
| Ran out, or was cancelled | Any | With its `gcall-ring`: the generic missed call becomes the group call's, and stays beside it if the ring held a second wake or an earlier missed call still stands. With the start alone: the plain notification beside the generic missed call, for nothing ties the two |
| Answered, for another ring id | Live | With its `gcall-ring`, the Answer is not this call's. It rings only if the answered ring ends without a call within 10 s of the start being read; otherwise the plain notification, which is final |
| Answered, and the fetch ran out before a `gcall-ring` claimed the ring | Any | The generic missed call, which stays beside what the start alone gets, unless that rings or joins |
| Answered, and the app locked or another call rings since | Any | One missed call |
| Ended, and a 1:1 offer with its `ring_id` was read | Any | The plain notification; the generic missed call stays that caller's |
| Rings | Over, not started by the member that rang, or no start in time | One missed call |
| Rings or answered | Said to be over by a member who did not start it | It waits for the first look at the room, within the 10 s, and then goes by the rows of a live call or of one that is over |
| Answered | Over | "Call ended" |
| Answered, and the IP sheet stands unanswered for 45 s | Live | "The group call is not available right now"; the call stays in its chat |
| Answered | Not started by the member that rang, or no start in time | "The group call is not available right now"; a start that still comes has its own rule |
| Any | Another call is on, or it is older than 45 s and was not answered | The plain notification |
| Any | Ours, or joined or declined here | Nothing more |
| Any, not answered here | Joined or declined on another device of ours ([calls](calls.md), "Handled on another device") | Nothing more, and no missed call |
| Rings | Rings here already from its start | The generic ring ends |
| None | Its `gcall-ring` was read | The start's own rule; the wake with that `ring_id` does not ring, and the next call of the group, with its own id, does |
| Ended less than 60 s ago, unexplained | Only the start was read | The plain notification |

A join after an answer opens the call's window. Android refuses that without a word when the person has left the app meanwhile, so a silent
"Ongoing call" notification that opens the window stands until it has opened, the call is over or 5 minutes have passed. The microphone opens
only in the window.

The two windows are one screen to the person. The group call's opens with no starting window and no animation over the ring's, which shows
"Connecting" until it is covered, 3 s at most, and it shows the same, naming nobody, until the call is up. A hang-up meanwhile counts whichever
of the two takes it: nothing is joined, and a join on its way is taken back.

A call that was answered from its ring while the app had no window of its own, in the background or not, ends in the group's chat, so that the
person is not left on the home screen; Back leads to the chat list. That is for a call that had connected and ended with its window in front on
an unlocked phone. The app's own lock still comes first, and the PIN of the call opens what it did before. After a ring that was declined,
missed or failed, with another app in front, behind the phone's lock, or with Nyx open before the call, the person is back where they were.

The age of the call is the relay's `age_ms` and the time since on the monotonic clock, not what the phone's own clock says. A muted, hidden or
larger group claims nothing. A chat notification beside a generic ring makes no sound.

## Group frames

Fan-out from our group DID over the pairwise ratchet, like every group frame. The receiver checks that the sender resolves
to the group the frame names as a member that has not left.

| Type | Body | Sent |
|---|---|---|
| `gcall-start` | `group_id`, `call_id` (UUID v4), `secret` (32 bytes, base64url), `media` (`["audio"]` or `["audio","video"]`) | Control outbox, waking, once the starter's own media has connected to the room |
| `gcall-end` | `group_id`, `call_id` | By the last participant to leave. Quiet: it goes only behind another frame to the same member, but at once to a member whose start was ACKed less than 60 s ago |
| `gcall-ring-key` | `group_id`, `key` (32 bytes, base64url), `n` | By the main device, for the DID it sends from, to each DID a start fans out to. Quiet. Dropped from a linked device |
| `gcall-ring-key-device` | as `gcall-ring-key` | By a linked device whose platform has push, for its own DID. Quiet. Filed under the device, dropped without one |

The start is held back until the starter is in the room, so a peek that follows it finds someone. A starter who hangs up before
that has announced nothing, and so tells nobody that anything ended.

An end must be true, since it takes the call from everyone who is not in it. So a participant says it only when nobody else is in the
room, whoever they are, and not while it is reconnecting to a room it lost with others in it. A receiver that is in the call with at
least one proven member ignores the end; the last of them to leave says it again. One that is alone in the room leaves too, at once or,
if it was reconnecting, when it is back and still alone, and announces nothing: the call's Join is gone for everyone. After a tap on a
call button that met no member, a new call takes its place as below.

Out of the call, the starter's end counts at once: it is the hang-up that stops a ring. An end from any other member is checked against
the room, peeked once for at most 3 s. With someone in it the receiver asks again 11 s later, since the mediator keeps a count for 10 s,
and drops the end if someone is still there. Any other answer, or none, makes the end count. A call has one such check at a time, and
joining the call stops it. The check is kept in memory only.

The end stops a ring, so it is worth sending by itself only while the phones may ring. Within 60 s of the start's ACK the member is
online or still in the offline period the start already woke, and the mediator wakes nobody twice for it. Any later end could bring a
wake of its own, and stays quiet. The minute is kept in memory, per call and member: after a restart of the app every end is quiet.
A phone whose app locked during the call keeps its session until the end is queued and was tried once, 5 s at most; the device itself is
free for another call at once. An end that was not sent by then waits in the outbox for the next session.

A `call_id` seen before is ignored. A start makes one row of `group_calls`; the banner of the chat follows the lowest `call_id`
of the open ones that no banner has hidden since the app started, and shows only while someone is in its room. A call the
banner hides (an end was seen, or its room was found empty or unanswered as below) stays hidden for the rest of the app's run,
so a stale row whose end never came cannot mask a newer call; the banner moves to the next open call. The call this device is
in is followed before any other. The chat peeks the room, on the route a join takes, when the
banner would show and then after a random 4 to 5 s each time, only while the chat is on screen and the app is in front. Only
`{n: 0}` hides the banner, leaving out those of the
first 15 s after the start, when the starter may not have connected yet; that room is not peeked again. Any other answer (offline, 404, 429, 503) keeps it and waits at
least its `Retry-After`, but only until 2 minutes have passed since the start or the last answer that found someone: then the
banner hides with no further peek. The banner of the call this device is in always shows, and every pass while we are in it
counts as an answer that found someone. A call we leave while others are still in it counts as live for 2 minutes after we leave
against answers that are unknown, so a member who stepped out sees Join and goes back to the same room. The room is peeked once,
3 to 5 s after we leave, and one `{n: 0}` in that window hides the banner at once, even within the first 15 s: we just saw the call. The end of the call hides the banner whenever it comes, as the call stops being live. A start or an end older
than 12 hours is dropped from the outbox. A call whose end is queued before its start left removes the start and sends nothing.
A start that a restart of the app finds unsent is dropped too, since the starter is no longer in that call.

The chat keeps a row per call by its start. The row says missed only of a call with an end that this device was not in, and
answered when it was in it; a running call the banner does not offer says neither. A length is left out when the end lies more
than 12 hours after the call was stored, as that is when an unended call was swept. A call older than the oldest loaded message
waits for the page of its time, 1:1 calls too.

### Join, never a second call

While a call of the group is on, the banner and the call's row offer one Join of the call the banner follows (Return for the call
this device is in, which wins over the others). The voice and video entries of the chat menu stay, and each joins that call instead of
starting one, the video entry with the camera on. A start tapped before the banner
shows a call joins the open call instead, if there is one: the call this device is in, else the open calls (as the banner takes
them) in `call_id` order, each peeked once for at most 3 s with the clock read before the peek, and the first that has someone in
its room, is younger than 15 s, has no answer and is younger than 2 minutes, or was left by us with others in it less than
2 minutes ago and answers nothing known, is joined. Only if none is, a new call starts. While that peek runs the banner says
"Connecting…", with nothing to tap, and a second tap on a call button does nothing.

### An empty room

A row can outlive its call: the end is quiet, and a phone that died sends none. So a joiner who is alone in the room gives it up. The
time runs from its own media connection (and again from each reconnection): 8 s after a tap on a call button, 20 s after Join on the
banner, the call's row or the ring, so a member who is reconnecting has time to be back. Anyone in the room stops it, on the roster or
not. If they leave without having proved themself, it runs again from their leave; once a member has proved to be there, the
joiner stays until the person hangs up. A starter waits without end.

A second time runs beside it for a room that is not empty: a joiner to whom no member has proved to be there 30 s after its own media
connection, or after its last reconnection, leaves, whoever sits in the room. Nobody who comes or goes restarts it, and the first proof
stops it for good. The one exception is another device of our own account: while it is in the room the time does not run out, and it
runs again from that device's leave, so the two never part for want of a member. The joiner does not mark the call ended and announces nothing, since others may be in it; the banner and a tap do not
follow that call again while the app runs. A starter waits without end here too.

An app from before device seats drops what a linked device sends, so a member on one and a linked device never prove themselves to each
other. A linked device that has sent a `need` to a member's main device waits longer while that seat is in the room: it leaves in the
same way 5 minutes after its first media connection, if still nobody has proved. After 30 s without a proof from any seat of that member
the call says "<name> needs to update Nyx so you can hear each other on this device", one member at a time, until a seat of theirs proves.
Nothing is heard either way meanwhile, since our key goes only to a pid that has proved. A seat that was asked and leaves may be
reconnecting, so the joiner stays at least 20 s more for it. The main device does none of this.

When the first time is up the joiner leaves, marks the call ended here and announces the end, which is true: it was the only one in the room.
After a tap on a call button another call takes its place, after either time, with the microphone and the camera as they were and under the
same answer to the IP sheet, since the person asked to call this group. It does so only while the call screen is in front of them and the
app is unlocked, and only once per tap: the second empty call ends for good. A member may have begun a call meanwhile, so the open calls
of the group, without the one just left, are asked first as a tap asks them ("The banner"), and the one that is on is joined; a new call
starts when none is. The screen says "Connecting…" while they are asked, and a hang-up there ends everything. Otherwise the screen says
that the call has ended.

### Microphone and camera

Everyone starts and joins with the microphone on, from the ring, the banner, the row or a call button. Without the microphone
permission the app asks first, and a refusal says so and joins nothing. The camera is on only when the person's own tap was on the
video entry. While the microphone is off, the call screen says "Your microphone is off" above its controls. A call that takes the place
of another one (see above and below) keeps the microphone off if the person had turned it off.

Two members can still start at the same moment. A starter whose own call is younger than 15 s and has no one else in its room, other
devices of its own account aside,
and who receives a `gcall-start` of the same group with a lower `call_id` after its own start, leaves its call and joins the
lower one, if someone is in it: the lower room is peeked for at most 3 s. A `not_found` is never given way to. A room that is empty or
answers nothing is asked again 4 s later, since its starter may be between two seats; it is given way to if someone is in it then, or if
it answered nothing both times. Of several lower calls the lowest that is on is followed, so a higher one waits until those below it
have answered. The 15 s are those between our own start and the arrival of the other. A call whose row was there when ours began is not one of the two; which came first is read from the
rows, never from a clock. It announces the end only if its own start was already sent and nobody is left in its room, another device
of ours included, which then gives the room up as a joiner does ("An empty room"); a start that was not sent leaves nobody who hears of
its call.

### When a call is not started or joined

A start opens the call window at once and waits there for a session with the mediator, 10 s at most. An open whose answer does not
come (10 s) or whose connection is lost is sent again under the same frame id, three times in all. A join needs no session: it is
an HTTP request and the SFU.

A join whose request got no answer in 10 s or a 5xx, or whose room did not connect, is tried again 1 s later, then after 2 s, then every
3 s, until 30 s after it began; the window says "Connecting" meanwhile. Each attempt is a new pseudonym, and the room of the one before is
closed first, so nobody is in the call twice; the SFU can show our earlier seat until its own timeout, and it counts as nobody. The mediator gives a room 240 seats for its whole life, so a call takes four in a row at most
whose rooms do not connect or are lost within 30 s, and then ends. A call that loses its room later than that asks for the next seat at once,
and one that loses it earlier after the same waits. Over Tor each attempt after a failure has another circuit, and goes to the onion host
that answered last, but for every third one of the call, which asks the spare. A 404, a 429 and a hang-up end it at once. Every request
holds the room's circuit while it is on its way, so a peek or a ring that ends does not close it under a join.

Every refusal is one sentence:

| Reason | The person reads |
|---|---|
| The call's end was seen, its row is gone, the join is the mediator's 404, or the room stayed empty (see "An empty room") | This group call has ended |
| `rate_limited` on the open, or a 429 on the join | Too many group call attempts, try again later |
| A one-to-one or another group call is on | You are already in a call |
| Any other refusal or silence of the mediator (`forbidden`, `invalid`, no session, no answer), a 404 on the starter's own new room, a group with nobody else in it | The group call is not available right now |
| The media did not connect over a relay | The call could not be connected |
| No `room` token to spend | Starting a group call needs a subscription, then the paywall |
| A start or a join on a linked device that has no DID of its own in the group yet, or none that may write ([mailboxes](mailboxes.md)), and a start there that no member can get, as they do not know the device yet | This device isn’t ready for this call yet. Use your main device. |
| The IP sheet was not confirmed, or Tor came on after it was not needed | The sheet, again |

A start or a join reads the lock again at the moment the room is entered: after a lock, or past its deadline, the call is not
available, though a backup or a transfer may still hold the session open. A call that was joined reconnects and changes rooms as before.

### Ring

A ring is watched. The room is peeked, on the route a join takes, 4 to 6 s after the ring began and then every 4 to 6 s (each wait
drawn at random, so members' peeks do not line up). An answer of `{n: 0}` stops the ring at once. A 404 with the mediator's own body,
`{"error":"not_found"}`, is asked again 2 s later, and a second one in a row stops the ring as an empty room does: a starter leaves only
after its room was opened, so the room of a ring is not late, it is gone. Any other answer, including an unknown one (offline, a 404 with
another body, 429, 503, a mediator without the route), leaves it ringing, and an unknown one with a `Retry-After` waits at least that
long. On Android no peek goes out while this device is in a group call; the ring is peeked again once the call is left. The 45 s cap stays as the fallback. A start that is already 2 s old when it would ring is peeked once first, for at most 1.5 s: an
empty room or one `not_found` gives the plain new-message notification and no ring; an unknown or late answer rings. The
watch ends with the ring: when the person joins here or on another device of theirs, when the app locks, when a push-woken ring is answered (as missed) and when the call's end is seen. The server keeps a count for 10 s, so a ring stops 5 to 16 s after
the last participant left. Decline silences the ring, and its watch goes on as for a ring nobody answered; it posts nothing when
it ends.

On Android the ring is the 1:1 ring's notification: the incoming-call channel, `CallStyle` with Answer and Decline, a full-screen
intent, and "Nyx" with "Group call started" for a name. A tap on it, a locked phone or a dark screen opens the ring's own screen, which
the app opens itself where it may draw over other apps, as for a 1:1 call. With the app in front on an unlocked phone the first group ring
opens that screen by itself, unless a 1:1 call rings; Back leaves the ring in its notification, and so does a 1:1 ring that begins.
While that screen shows it rings and its notification is away, as for a 1:1 call. It shows over the lock screen and closes with the
ring. Answer asks to unlock the phone first, then for the PIN if the app is locked; a call that was joined never shows over the
lock screen. Do Not Disturb, a mute, a hidden chat and a call that is on keep the ring away as before.

A ring that nobody answered, however it stopped (the end, an empty room, the 45 s, the app lock), leaves one silent-under-Do-Not-Disturb
"Missed call" that opens the Chats tab, since the Calls tab lists no group call. A join or a decline leaves nothing, and a later join
takes the notice away. A start that did not ring has its "New message" and never a missed call as well.

From `secret`, HKDF-SHA256 with an empty salt and 32 bytes of output: `join_token` = info `navia/gcall-join/1`; `room` = hex of
the first 16 bytes of info `navia/gcall-room/1`; `pid_key` = `navia/gcall-pid/1`; `ratchet_salt` = `navia/gcall-salt/1`;
`dc_key` = `navia/gcall-dc/1`.
`group-calls-vectors.json` pins every output and the pid for a fixed secret, the key message of a fixed key and one data-channel
packet (under `data_channel`); both apps check it.
The frame cryptor's ratchet salt is the UTF-8 of the call id.

## Inside the room

### Seats

A device sits in the room under its **seat DID**: the main device under the account's root DID in the group, every other device
under its own device DID. The signed device lists say which DID is whose. A receiver knows the seats of every member of the roster,
the root and each device its list names, and maps a pid to a seat and through it to the member. What a person sees names the member;
the pid and the pair session are the seat's. A member can be in the call on two devices.

- **Keys.** They go inside the pair session of the two seat DIDs. A message from a seat that is not a root carries `"root"`, and its
  receiver takes it only when that is the root its own copy of the list gives the seat, so a member who signs a list naming
  another's device cannot have that device shown as itself.
- **Two devices of a member** are two participants. The later one is named "<name> (on another device)".
- **Our own account's other seats** get cover packets only, never a key, and are never shown. Nothing of theirs is subscribed. One
  in the room is somebody: a hang-up of one device does not end the call the other is in. A seat under our own DID that is not ours
  now is what is left of an earlier one, and nobody. A leave of one rotates the key as the leave of anyone who was sent it does, so a
  forged seat of ours can force one rotation per 3 s.
- **Changes during the call.** A device that leaves its member's list is a removal, as of a member, and rotates the key. So is every
  seat of a member whose pinned identity key changes, after which the seats are looked at again. A seat that is looked at again, or
  mapped to its member late, keeps what it last said of its microphone, camera and screen.
- **A list a member does not have yet.** Linking a device wakes no contact. The main device queues each contact's copy of the new
  list quiet, and it leaves behind the next frame to that contact. Below Maximum it leaves sooner in two cases: the linked device
  asks for the chat (`announce`, `{conv, at}`), or a message of that contact that names an older list reached the mediator within
  10 s of the main device's clock, and the list goes right behind it, once for each recipient and list. A linked device sends a
  contact it has not heard from, by a frame or an `init`, no `init` and no call until the chat is announced: it asks when a message
  waits for a session, when it places a call, before it joins a group call and before the start of a call it made leaves. A
  call waits 3 s for the answer. What waits is
  found in the stored messages, at each connect, so a closed or locked device loses none, and a message that waits looks unsent.
  The answer is `{"announced": …}`, naming the asked chat, with `"owed": [did, …]` for the recipients whose list cannot leave yet.
  The asking device takes an answer with `announced` also when it no longer waits for the ask, as after a lock, in an open session
  and from its main device alone; one without `announced`, as from a main device before this, only while it waits. A device removed
  while its ask waited its turn is served nothing. A contact is owed only where its
  own DID is named, as its other devices learn the list from it; the others go on. What is owed, or gets no answer, is asked for
  again after a pause that grows from 30 s to 15 min, and at the next connect. The main device does not pack a list for a
  recipient it has no session with, which would ask for one. It sends nothing for an ask whose `at` is more than ten minutes from
  its clock and answers `stale` with its time in `now`. An ask answered so within ten minutes of being made gives the time by
  which the next writes `at`, and that one goes after the pause; one that had lain longer tells nothing of the clocks and is
  asked again at once. It answers `main-only` at Maximum, and at every level for a chat that still speaks from a mailbox, which the linked device
  never asks for from a mailbox of its own either; a main device up to 1.0.2 answers `unsupported`,
  which counts as announced, as it sends the list at linking. A linked device asks a waiting contact for a session again no sooner
  than a day later while the chat is a day old or less, and a week later after that, and asks nothing for a pair of no chat. A main
  device that removes a device sends no list of its own either, unless the person says that device is lost or stolen.
- **A start on a linked device.** The room is opened with the device's seat DID, which takes the `room` mark, and the
  `gcall-start`, the `gcall-end` and the `gcall-ring` go from that DID. A receiver takes each as the member's, so the call, its
  line and its ring name the person. The chat is announced only once the device is in its room, right before the start leaves, so
  a start that fails sends no list that would wake a member for nothing. Nothing is asked where every member knows the device, or for
  a chat that still speaks from its mailbox, which the ask would tie to the account. A member still owed a list does not end a
  call that another member can get. Where no member knows the device after the ask, or none was made, and no start has left,
  the call ends with the sentence of a device that is not ready. The
  account's other devices get the start as a `sent`
  item: a call of their own, with its line and no ring or notification.
- **A start from a member with an old list.** A main device that receives a `gcall-start` whose `dl` is stale relays
  the start to its linked devices, as it relays a message, so their ring is counted from when the main device received
  it; an app up to 1.0.2 drops that relay. It owes the sender the list and, below Maximum, sends it at once, only for a
  call that is new to it and once for each recipient and list. At Maximum the list waits for a frame of that chat. A
  linked device does not take a relayed start the main device received more than 5 minutes ago.
- **Sessions made in the room.** A device's first contact with a seat can be a pre-key message on the data channel. The message is
  checked (call, pid, root) in the same write that opens it, so a refused one leaves no session behind. The session it makes is held:
  nothing is sealed for the pair and no connect serves it while the call is on, so nothing owed to the pair leaves while the seat is
  new and ties it to an account at the mediator. After the call each held pair is released after its own random wait of 30 to 300 s,
  or with the next frame from it, at every level. A call that begins before then holds it again. The hold is in memory: an app that
  was killed serves the pair at its next connect.

- **Participant id.** `pid = hex(nonce || tag)`, `nonce` 8 random bytes per join, `tag = HMAC-SHA256(pid_key, nonce || seat DID)[..8]`.
  A member computes the tag for each seat of the roster and so maps a pid to a seat; the SFU cannot. A pid is new at
  every join.
- **Data messages.** Reliable data on the topic `nyx`, to one pid, unencrypted by the SDK (only media is). Every message is one packet
  of exactly 2048 bytes, so the SFU sees neither what a message is nor which pairs have a session:

  ```
  packet = nonce(12) || AES-256-GCM(dc_key, nonce, aad, block)
  block  = u16be(len) || body || zeros          (2020 bytes)
  aad    = "navia/gcall-dc/1" || sender pid || recipient pid   (ASCII)
  ```

  `body` is the raw ratchet ciphertext of the UTF-8 JSON
  `{"t":"key"|"need","call":<call id>,"pid":<sender pid>,"i":<key index>,"k":<base64 key>,"root":<the sender's root DID>}`
  (`k` only in `key`, `root` only from a seat that is not a root; no binary format), or empty for a cover packet. The largest pre-key message (about 1.8 kB with a `root`) fits in the 2018
  bytes a body may take. `dc_key` comes from the call secret, so every holder of it can open the outer layer and only the pair
  can open the body. A receiver drops a packet of another size, one that does not open (a packet replayed to another pid does
  not, because the pids are in `aad`), one whose `len` is over 2018, and a cover, without a trace. It drops a message whose `call` is not
  the current call or whose `pid` is not the sender's pid or maps to no seat of a current roster member, or a device seat's message
  without the `root` of its list. No DID and no DIDComm envelope goes
  through the SFU. `RatchetService.openLive` opens the body on the pair's existing sessions, and takes a pre-key message (the
  first message of a pair whose session has only sent so far) only for a pair whose identity key is already pinned. It never
  journals and never asks for a reset, because the carrier is untrusted.
- **Uniform fan-out.** When we send our key at a hello, a welcome, a rotation or a reconnect, every other identity in the room
  gets exactly one packet: the real one where the rules below allow it and the pair has a session, a cover everywhere else. A cover
  costs no ratchet state.
- **Proven.** A pid is proven when a message from it opened in the ratchet session of the seat its tag maps to, with matching `call`,
  `pid` and, for a device seat, `root`. A `need` proves as a `key` does. Proof ends at a leave or a roster removal. The LiveKit identity alone proves nothing: the
  join token is shared by everyone who has the secret, so anyone with it can pick any pid.
- **Shown only when proven.** A participant appears only after it is proven, whenever that is. A pid that maps to no one on the
  roster is looked at again when the roster grows. So is a pid a later roster or device list dropped while it stayed in the room,
  since a member's move can be stored in two steps: it joins anew and proves itself again.
- **Heard only when proven.** Nothing is subscribed by itself. A remote track is subscribed only when it is published with GCM
  encryption and its pid holds a key, which only a proof sets; a track published with no encryption is never subscribed, since the
  SDKs play it as it comes. A camera is subscribed only while it is shown.
- **Held to it on the device.** The apps switch off a track that arrives outside this rule, give it back and do not draw it.
  Android also checks the audio it receives against the tracks of the call: it mutes the call for audio that belongs to none
  of them, and leaves when that stays. Both checks act on what the media library tells the app, and the check of the audio is
  Android's alone: the rule is the app's own and not a proof against the media server.
- **Sessions.** The SDKs key participants by identity, so a second session under a pid in use can replace the first in place. The
  participant sid is followed per pid: a new sid is a leave and a join, and the leave of a session already replaced is no leave.

- **Screen share.** A participant publishes its screen as one extra LiveKit track of the source `screen_share` (VP8, 15 fps,
  1.5 Mbit/s) under the same frame keys as its camera, so it is end-to-end encrypted the same way and a frame without a key is
  dropped. There is one screen at a time: a participant that starts sharing replaces the shown one, and ours stops when another
  starts. Every client subscribes to the track and draws it as one large tile apart from the cameras, aspect-fit and zoomable;
  only the desktop app publishes one.
- **Audio route.** A group call starts on the loudspeaker, with or without video, unless a wired or Bluetooth headset is
  connected; the speaker control moves it from there, as in a one-to-one call. On Android the loudspeaker is Telecom's preferred
  starting endpoint, then requested again (twice at most) as Signal does; where Telecom keeps the call on the earpiece all the
  same (ColorOS), the audio manager's communication device moves it, until the person picks another route or a headset comes.

## Keys

One sender key per participant (32 random bytes), used by the frame cryptor of the media library (AES-GCM per frame, codec
header bytes in clear). Each key goes to each other participant inside the pairwise ratchet session of the two seat DIDs.
The key provider is given the raw key bytes (not hex), per-participant keys (`sharedKey` false), HKDF as the key derivation
(both livekit-android 2.32.0 and the Swift SDK 2.21.0 offer it), 256-bit keys, ratchet window 16, key ring 16, frames dropped
while a cryptor is not ready, and `NYX-GCALL` as the clear magic bytes. The media server replaces `NYX-GCALL` with its own trailer
at the join; a frame with that trailer passes only when it is one of LiveKit's fixed blank frames (silence or a black picture), so
the server can add blanks under any name and nothing else. The Android build fails when its libwebrtc no longer checks this.

- **Before a proof.** Our key, in whatever message, is sealed only for a pid that is proven. A pid of a member gets one `need` when it
  appears, whether it was in the room when we connected or came later: it proves us to that pid and asks for its key. At most eight of
  these blind sends to one member are out per connect, and three to one pid; a further pseudonym of that member gets a cover packet, so a
  ghost holding many pids costs the others nothing. When a pid is proven, what was sent to it blind no longer counts.
- **Hello.** A pid that was in the room when we connected is sent our key at once when it is proven, by its `need` or by its key: the
  key as it is, or the pending one while a switch is under way. The 1.0 apps send theirs on connect, before any proof; a room may have
  both, and each side then hears the other in the same time or one hop later.
- **Join.** A newcomer is sent our key only once it is proven. Proofs within 500 ms share one ratchet step, which the others follow by
  ratchet within the window. A newcomer that is never proven causes no ratchet step. While a rotation waits for more leaves a newcomer
  is not welcomed: it gets the fresh key with the others, or the current one when it asks.
- **Leave or removal.** On a leave of someone who held our key, or a `group-remove`/`group-leave` seen during the call, the sender
  waits 3 s for more leaves (at most 10 s in all), then draws one fresh key, sends it to the proven participants that stay, replacing
  the old key in place at index 0, and uses it for its own frames 250 ms later, after the others have it. No timer runs while a
  media event is being handled, and no message is sealed under the key lock: the keys move there, and the packets are sealed and
  sent after it, in the order they were decided. The leaver's key is overwritten with random bytes at every index of the ring and
  forgotten at once, so what it held opens nothing, even under a pseudonym it comes back with. A key from a pid that has left,
  still on its way, is dropped. A key at any index other than 0 is dropped, since only index 0 is overwritten at a leave. The removed member's pseudonyms map to nobody from then on. If we are
  the one removed from the group, the call ends and nobody is told. A linked device whose account root moved twice can read a
  roster of the first move beside the DID of the second: it waits for the next one while the stored roster names us. There is no room-level kick: a removed member holding the
  secret can keep a seat and see the shape of the traffic until the room lapses.
- **Reconnect.** When the room comes back under the same pseudonym, who is in it is compared with who we thought was: a missing
  participant is a leave, an unknown one a join. Then our current key goes to every proven participant and one `need` to
  each participant. The blind sends of the unproven ones start again from none, since those before the drop may be lost. If the seat is
  lost and a new pseudonym is asked for, the call starts over with a new key and a hello.
- **Early messages.** What a newcomer sends the moment it connects can come before the room has told the others of it. A key or a
  `need` from a pid that is not present yet is kept and counts once that pid appears (as ringrtc keeps a media key from a device it
  does not know yet). That pid is then sent a `need` as any other: it has no proof of us yet, and without one its next key would not
  come to us.
- **`need`.** A participant whose key has not come is sent `need` again, 3 s after it appeared if it was there when we connected and
  5 s if it came later, then every 5 s until the key comes; an unproven one only while its member has blind sends left. When the frames
  of a proven one fail to open, its key counts as not come, and it is asked at once unless that was done less than 5 s ago; the frames of
  an unproven one ask for nothing. A `need` is answered with the pending key if a switch is pending, otherwise with the
  current key, at most once per 5 s per asker.

Media keys live in memory only; the call's `secret` is kept in `group_calls` until the call ends or 12 hours pass,
and neither is part of a backup.

A participant who conspires with the SFU can forge another participant's media, since receivers hold the sender's key. That is
the property of sender keys, and is stated, not fixed.

## Levels

Standard: everything direct. Medium and Maximum, and a mailbox group DID or one that cannot be told from a mailbox: `gcall-open` goes on the Tor socket or the mailbox's own
link, `/gcall/join` and `/gcall/peek` through the onion listener, then the per-call IP sheet of 1:1 calls is confirmed, and media and the SFU's
signalling go from the phone's own address to the media node. Nothing is sent to the media node before the sheet is confirmed,
for starting and for joining. The confirmation is for that one call: it ends with the call, is kept in memory only, and does not
pass to the lower call of two started at once, which is then joined from the banner. It does pass to the call that takes the place of
an empty one, which is the call the person asked for. A call that was not confirmed is left when the
level is raised to Medium or Maximum during it.
The selected local candidate must be a relay candidate, or the call is left.

At the Tor levels the join and the peek of a room use a Tor isolation key of their own, `nyx-gcall-<room>` and with `-<n>` after `n` failed joins and unanswered peeks of the banner, counted round to 7,
on a client that shares no connection with anything else; the account's blob key is never used for them, since blob grants are issued to an account and its
circuit would tie the room to it. The banner, a ringing call's watch, a tap and the call itself each hold the key while they ask
about the room; the port is opened at the first request and closed when the last holder gives it back, so the banner that stops
asking never cuts the circuit of a join in flight. A peek for a tap, a ring or the check of an end has a hard budget of 3 s, and one for
the banner, which nobody waits for, 10 s, as a join: the request is cancelled then and the answer is unknown. A peek of the banner without
an answer moves the room to its next key, so to a new circuit; the port before stays open for a join or a call that uses it, and the peek
does not count towards the tries of a call. Every third peek after failures in a row asks the spare onion host. At Standard nothing changes: the clearnet address is known to the mediator from the socket anyway.
