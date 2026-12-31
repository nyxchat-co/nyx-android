# Push: background delivery

> The wire format is specified in section 10. Push wakes of the [protocol specification](https://github.com/nyxchat-co/navia/blob/main/docs/protocol.md). This page covers what the Android app does with it.

When the app is closed, the mediator wakes the phone with a push that carries no content. The push says only
"something of this kind arrived"; the phone shows a generic notification, and the message is fetched after the
person unlocks the app. Two transports carry the wake: Firebase Cloud Messaging and UnifiedPush. One APK has both.

Types are under `https://didcomm.org/navia/1.0/`. All requests are control frames from the socket DID to the
mediator, carrying the connection's `session` nonce, and are available only on a connection whose AUTH ACK
session lists `push/1`.

## Decisions that shape it

- A push never carries content, sender, recipient or conversation. It carries a kind, sealed under a per-device
  key, in a constant-size payload.
- The app never opens Navia or SQLCipher in the background and never dials from a push. A woken app decrypts the
  kind, posts a generic notification and does nothing else, whether it is locked, in the background or cold. The
  messages stay on the mediator until the PIN. The one request a wake can lead to is a ring dismiss, which the
  person's Decline of a ring sends without opening either (see [calls](calls.md), "Ring dismiss").
- Background delivery is on by default once the PIN exists, and a Settings switch turns it off. Analytics is not
  part of the app, so no Firebase analytics terms apply.
- A whistle account is never registered for push and never advertised on the main socket. A reply to a whistle
  shows when the app is open.

## Registration

**`push-register`** body: `session`, `platform` (`fcm`, `apns`, `apns-voip` or `unifiedpush`), the transport's
address, `push_key`, `wakes` (a non-empty subset of `message` and `ring`; `ring` only when `call/2` is listed) and an
optional `dismiss`.

- `push_key` is 32 random bytes the app generates for each registration and imports into the Android Keystore as
  an AES-256 decrypt-only key (GCM, no user authentication), then drops. It travels only in this frame, which is
  authcrypted to the mediator, and is used only to seal this registration's wake payloads. Two key aliases rotate,
  so a pending registration never loses the key of the one in force.
- FCM: `token`, 1 to 4 096 printable characters. Before storing, the mediator makes one `validate_only` FCM
  request for it. UnifiedPush: `endpoint`, `p256dh` and `auth` (the WebPush keys), no `token`, and only to a
  mediator that lists `unifiedpush/1` and a 87-character `vapid` key.
- The notification permission is asked for once, when Home first shows with background delivery on; a registration
  does not wait for it.
- One registration per account and platform; a new one replaces the old one, key included. A token already
  registered under another account is refused `forbidden`, and the app then deletes its token, fetches a fresh one
  and registers that. Organisation accounts may not register. At most 6 `push-register` frames per account per hour.
- ACK means stored. No answer within 10 s means not stored, and the app retries on its next authenticated
  connection with a fresh id and a fresh key. The app sends one push frame at a time and builds each from its
  current intent when it sends it, because the frame the mediator received last decides.
- The registration runs after each authenticated connect when it is pending, the computed `wakes` changed or the
  last one is 7 days old, and once a day on a connection that stays up (a Tor socket can last weeks). The mediator
  purges registrations not refreshed for 90 days.
- `wakes` contains `message` only while background delivery is on, notifications are allowed and the `messages`
  channel is not blocked, and `ring` only while background delivery is on and calls are listed and the app can post
  the ring notification.

- `dismiss` says whether this phone takes the dismiss of a ring (see [calls](calls.md), "Ring dismiss"); absent means
  no, and `true` needs `ring` in `wakes`. The app sends `true` only while unlocked at the Standard level. It sends
  `false` only to withdraw an earlier `true`, which the mediator counts apart from other registrations. Before the
  level is raised, the app sends the registration with `false`, with the token or endpoint on record so that neither Google
  nor the push app is asked for one, and waits for the ACK for 3 s at most; a restore that raises the level does the same.
  Where the mediator refuses the frame or the credential (`invalid`, `forbidden`), or nothing could wake the phone, it sends
  `push-unregister "*"`. Any other failure leaves the registration as it is and the withdrawal owed, to go with the next
  registration; with no connection the raise does not wait at all. The phone posts no dismiss once a raise has begun,
  whatever the mediator holds.
  The desktop app receives no wake and registers nothing.

**`push-unregister`** body `session`, `platform`. `*` removes every registration and every wake type of the
account; it leaves the advertised class and call attributes, so calls keep working in the foreground. A single
platform removes only that one. Turning the switch off, logout and account reset all unregister,
delete the Firebase token and installation (only when one may exist) and delete both key aliases. A duress erase
sends nothing: it makes no network call, so the registration lapses on the mediator. Nothing contacts
Firebase before the PIN, or when UnifiedPush is selected or Play services is absent.

## Advertise attributes and hints

Each DID the app receives on is advertised to the mediator with a `class` (`chat`, or `connection` for a pending
invite DID or a pending direct DID), a `wake` list (a subset of `message` and `ring`) and, for calls, `call` and
`call_auth`. `wake` is `[]` while background delivery is off or the conversation is muted, and a deleted, closed or
blocked conversation is advertised once with no class and `wake: []`. An absent member means unchanged. At most 500
attribute changes per account per day. The `whistle` class no longer exists; the mediator refuses it.

A mute for a time is not advertised, as that would let the mediator tell chats apart. The wake path never opens
the database (Android's `PushWakeHandler`, iOS's notification service extension), so a message wake for a chat
muted for a time still posts the generic "New message", with sound unless the system's Do Not Disturb or Focus is
on. This limit stays.

The mediator is not told what a forward is: every forward to a DID whose `wake` includes `message` can wake it, and the
push says "New message" whatever the frame was. So an automatic frame never travels alone, with one exception below Maximum: the new
list of the account's devices goes at once when a device is linked or removed, and when a call starts from a member who does not have
it. `delivered` receipts are held on the device and written right behind the user's next frame to that peer; a whistle thread's
receipt keeps its short hold.

## When the mediator wakes

A message wake needs a forward to a DID whose `wake` includes `message`, a recipient that is not an
organisation account and a registration with `message`. If the recipient is offline the wake goes out at once;
if online, only when the entry is still unACKed 10 to 20 s later. Wakes coalesce: the mediator keeps the set of
kinds already woken in the current offline period and sends no further push for a kind already in it. A
`connection` DID causes at most 3 wakes a day, because anyone who saw a QR code can address its invite DID. Pushes
never block publishing, and a store that cannot be read means no wake. A ring wake is sent by the call relay (see
[calls](calls.md)).

## The push

An FCM HTTP v1 data message, never a `notification` block, so Google never sees display text. Every wake carries
`{"v": "1", "p": "<62 base64url characters>"}`. `p` is `nonce (12) || AES-256-GCM ciphertext (18) || tag (16)`,
always 46 bytes, under the registration's push key with the associated data `nyx-push/1`. The plaintext is the
format byte `0x01`, a `kinds` bitmask, an 8-byte ring id and an 8-byte dismiss secret. The ring id is random per ring
relay and zero in a message wake. The secret is zero in every wake but a ring whose caller asked for a dismiss and whose
callee takes one. Bits: `0x01` chat, `0x04` call (a ring), `0x08` connection, `0x10` cancel (the
ring with that id has ended; the other bits are the kinds already woken in the offline period); `0x02` was whistle
and reads as unknown.

| | Message wake | Ring |
|---|---|---|
| FCM priority | high | high |
| UnifiedPush `Urgency` | normal | high |
| TTL | 7 days | 30 s |
| Collapse key (UnifiedPush `Topic`) | `m` | none (one push per ring) |

A message wake is high for FCM so that it does not wait for a Doze maintenance window.

A cancel is an ordinary message wake (the same priority and urgency, 7 days, collapse key `m`) with the `0x10` bit, sent at most once per ring wake. A call that no ring wake was sent for has no cancel.

Google sees the token, the time, the priority, the TTL, the collapse key and an opaque payload of constant size.
It cannot tell chat from connection wakes; it can tell a ring from a message by the TTL and the collapse key, not by
the priority. A UnifiedPush message carries the same JSON as its body, and its push server can tell the two apart by
the TTL, the topic and the urgency.

## What a woken app does

`NyxMessagingService` and `NyxUnifiedPushService` inject only `PushWakeHandler` (no Navia, no SQLCipher, no Room,
no socket; `PrePinInjectionGraphTest` and `KeyFreeProcessStartTest` enforce it). The handler decrypts `p` under
either key alias, then for each kind bit posts a notification: "New message" or "New connection", on the
`messages` channel, one fixed id per kind, re-alerting at most once per 30 minutes. A payload that does not open,
has an unknown format or sets an unknown bit posts the neutral "New message" and never rings. A ring wake rings and starts no connection, Tor included: only the person's Answer does, and their Decline may post the one ring dismiss (see [calls](calls.md)). A cancel hands its ring id to the ring hook, which ends a generic ring still waiting for its offer (see [calls](calls.md)); the kinds beside the cancel bit post as usual, and a bare cancel posts nothing. The start of a group call wakes the phone beside its ring, up to
3 s before or after it. While the generic ring is up, a "New message" is withheld and every other kind posts without a sound, and one that a wake posted at most
8 s before the ring is taken back; how old it is comes from the notification itself, as each push may start its own process. The mediator may send no other
wake for a real message, so when the ring is over a withheld one is posted without a sound, unless the app is in front and connected by then, the call
that rang was read, or the ring left a missed call. `onDeletedMessages` posts the neutral text too. A wake that arrives while background delivery is off posts nothing. The notification
opens the app, which asks for the PIN, then dials, authenticates and drains; receipts go out as usual. A message
stored while the app is in the background over a socket that was already open also posts these notifications,
until the app lock closes the session. One stored while only a call's window is in front posts them silently, as that
window shows no messages; with the app's own window in front nothing is posted.

## UnifiedPush

For phones without Play services, or people who do not want Google in the path. Google stays the default, and a
phone without Play services wakes nothing until UnifiedPush is chosen.

- The connector keeps its distributor choice and WebPush keys in its own database, excluded from backups.
  `ConnectorUnifiedPushGateway` and `NyxUnifiedPushService` are the only classes that name it.
- The push state records the transport, the endpoint and its keys, the VAPID key the endpoint was made for, whether
  the distributor was lost and whether the mediator refused the endpoint. A wake posts only through the selected
  transport.
- Nyx never picks an installed push app by itself. At Medium, and at Standard without Play services, a push app
  that was not answered for raises one consent dialog naming it; until the answer no transport is selected.
  Approving stores the package with the SHA-256 of its signing certificate, and a package that later carries
  another certificate counts as unapproved. "Not now" declines it and the level's normal rule applies. Standard
  with Play services stays on Google and never asks, unless it was taken from the offer of Standard
  ([whistles](whistles.md)): while the way back is stored the rule of Medium holds, so that tap hands nothing to
  Google. The endpoint must be `https` with a host, no user info and
  port 443 or none, as the mediator requires.
- Switching registers the new transport first and deletes the old transport's registration only after the new ACK,
  so a switch that never finishes leaves the old way working; Settings says "Not finished yet".
- A removed distributor drops the endpoint, sends `push-unregister` for it and keeps UnifiedPush selected; the app
  never selects Google by itself. An endpoint the mediator keeps refusing as `invalid` is recorded as refused, and
  Settings says the push server must be on the public internet over https on port 443.
- Duress erase takes this install out of the push app before the wipe deletes the connector's database, with a
  local broadcast and no network call.
- What it shares: the push app's server sees the phone's IP address, that it uses Nyx and when it is woken. The
  Nyx servers learn which push server is used. Google is not involved unless the push app uses it.
- The `foss` build flavour has no Firebase and no Play services probe: Google push is gone for good there, so it
  behaves as the play build on a phone without Play services. `NyxMessagingService` and `FirebasePushTokenClient`
  are play-only; `NoPushTokenClient` stands in, and its deletes do nothing, so a logout's clean-up never stays owed.
- The texts about how notifications arrive follow `GooglePush`: the Medium level's hint for a phone without a push app speaks of
  Google only when Google's push is `AVAILABLE` (otherwise Nyx delivers while it holds its own connection), and the closed-app row
  in Settings names Play services unless the build is `ABSENT`, as foss is, when it names only a push app.

## Metadata

The mediator holds the device's push address, the push key (sealed), the DID attributes and the wake times. Google
(or the distributor) holds the token or endpoint and the wake times. Neither holds content, senders or
conversations. Push tokens are personal data of the processors named in the processing register.
