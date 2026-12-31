# Pay: anonymous subscription tokens

> The wire format is specified in section 5.10 Payment marks of the [protocol specification](https://github.com/nyxchat-co/navia/blob/main/docs/protocol.md). This page covers what the Android app does with it.

A subscription is proven to the mediator without saying who paid. The issuer (`nyx-pay`, reached over Tor) blind-signs
a fixed batch of tokens for one calendar month. The app spends a token at the mediator with `fund`, which puts a
**mark** on one DID for that month. While a DID carries the mark, anyone who knows it may forward to it. A token
carries nothing but a month, so the mediator learns that an account spent a valid token, and never which purchase,
store account, code or organisation paid.

Types are under `https://didcomm.org/navia/1.0/`. `fund` is a control frame from the socket DID to the mediator,
carrying the connection's `session` nonce, available only on a connection whose AUTH ACK session lists `pay/1`.

## Decisions that shape it

- A token is publicly verifiable, so the mediator holds public keys only and cannot mint. It is the same for every
  subscriber of a month: no per-user value is in a token, its challenge or its request.
- One token buys one mark: `(epoch, kind, DID)`. Kind `in` lets forwards to the DID through. Kind `ring` lets ring
  relays to the DID through. Fan-out costs one token for each DID funded, not one for each message or pair.
- The mediator stores no payer, no account bit and no pair. A mark is a keyed hash of the epoch, the kind and the
  DID, so a dump of the store holds no DID, queue or token.
- Who funds whom is a client rule, not the mediator's. The mediator only checks that a DID is marked.
- Nothing changes while `PAY_ENFORCE` is off. `fund` and the keys document work, the AUTH ACK says `enforce: false`,
  and no forward or ring is refused for want of a mark.
- Whistle sources and organisations never pay and never see this feature.

## Token

RFC 9578 token type `0x0002` (publicly verifiable, blind RSA 2048) on RFC 9474 `RSABSSA-SHA384-PSS-Deterministic`.
354 bytes, written in unpadded base64url (472 characters):

    token_type(2) = 0x0002 || nonce(32) || challenge_digest(32) || token_key_id(32) || authenticator(256)

- `authenticator` is an RSASSA-PSS signature (SHA-384, MGF1 with SHA-384, a 48-byte salt) over the first 98 bytes. The
  issuer signs the blinded message and the client unblinds it, so the mediator verifies an ordinary signature.
- `token_key_id` is the SHA-256 of the DER `SubjectPublicKeyInfo` of the month's key, where the SPKI carries the
  RSASSA-PSS object identifier with the parameters hash SHA-384, MGF1 with SHA-384 and a salt length of 48. A NULL
  after a hash identifier is accepted. Any other key shape is not a key of the scheme.
- The challenge is one fixed `TokenChallenge` for everyone: `token_type(2) || u16 length || issuer_name ||
  redemption_context (empty, one zero byte) || origin_info (empty, a zero u16)`. `issuer_name` is the
  `issuer_onion` of the keys document. `challenge_digest` is the SHA-256 of that structure. A token whose
  `challenge_digest` is another is `invalid`.
- A client sends `TokenRequest`s of `token_type(2) || truncated_token_key_id(1) || blinded_msg(256)`, 259 bytes, where
  the truncated id is the last byte of `token_key_id`.
- Crate of the issuer: `blind-rsa-signatures` 0.19.0 (MIT). The mediator verifies with the `rsa` crate 0.9 (MIT or
  Apache-2.0).

## Epoch

An epoch is a UTC calendar month, written `YYYY-MM`. The issuer has one RSA-2048 key for each epoch, and a token's
epoch is the epoch of its key.

- A token of epoch E is accepted from 7 days before E starts to the end of E. A token of a month already over, or of
  a month more than one ahead, is `invalid`.
- The AUTH ACK tells the client the month that is current and the first day of the next month's window, so the
  client does not depend on its own clock to choose a key.
- An `in` mark counts in its own epoch and in the next one, so a chat does not stop on the 1st before the app has
  renewed its mark. `ring` and `room` marks count in their own epoch only.
- The spent tokens of an epoch lapse 2 days after it ends, its marks 2 days after the next one ends: a client clock may
  run a day behind, and a replica a day late.
- A lapsed subscriber gets no new batch. Its `in` marks count to the end of the month after their own, its `ring`
  and `room` marks to the end of their own, and then the account is an ordinary free one. Nothing is deleted.

## Keys document

`GET /pay/keys` on the mediator (public, on both listeners) and `GET /v1/keys` on the issuer.

    {
      "version": 1,
      "generated_at": "2026-12-06T00:00:00Z",
      "expires_at": "2027-02-01T00:00:00Z",
      "issuer_onion": "<issuer host>.onion",
      "batch": 1024,
      "keys": [ { "epoch": "2027-01", "spki": "<base64url DER SPKI>", "key_id": "<hex SHA-256 of the SPKI>" } ],
      "sig": { "alg": "Ed25519", "key_id": "<directory key id>", "value": "<base64url>" }
    }

- It is signed offline with the directory key, by `sign-directory pay-keys`, in the directory's canonical form
  (RFC 8785 over the document without `sig`) and with the directory's signature module. The mediator holds no key
  that signs. `sign-directory pay-keys --in keys.json` takes `[{"epoch", "spki"}]`, computes every `key_id` and runs the
  mediator's own acceptance check before it writes.
- `spki` is base64url without padding. `key_id` is lowercase hex. `expires_at` is the end of the last epoch listed
  unless the signer shortens it, and no document is valid for more than 460 days.
- A document is accepted only when: the signature verifies under a configured directory key, `version` is at least 1,
  `generated_at` is not more than a day ahead of the clock, `expires_at` is after both `generated_at` and now,
  `batch` equals the mediator's `PAY_BATCH_SIZE`, there are 1 to 36 keys, each `spki` is a 2048-bit key of the scheme
  above, each `key_id` is the hash of its `spki`, and no epoch and no key appears twice.
- A token is accepted only under a key of a verified document. This stops a compromised issuer or mediator from
  serving one user a key of its own to tell them apart. The apps check the same document on the device.
- A client asks for the document on its routes in order, and starts the next route when one has not answered in 20 s:
  everybody gets the same document, and a purchase waits for it. A request to the issuer never overlaps its routes.
- Expiry: a document is valid until its `expires_at`, and that is checked on every use, not only when the document is
  loaded. A document the mediator or an app holds stops working at `expires_at` with no restart and no refresh: the
  mediator then answers `fund` as `unavailable` and spends nothing, and `GET /pay/keys` answers 404. A client never
  uses a document past its `expires_at`.
- Version: `version` is monotonic. Every new document must carry a higher `version` than the last one published, and a
  client refuses a document whose `version` is lower than the one it holds (the same version is not newer either).
  The mediator holds the highest version it has verified and ignores the others.
- `GET /pay/keys` answers 404 until a valid document is held, and otherwise the document with an `ETag`; a matching
  `If-None-Match` is answered 304. Every caller gets the same answer.
- `PUT /admin/pay/keys` (clearnet only, `Authorization: Bearer ADMIN_TOKEN`) verifies the document and stores it in
  the mediator's store. `version` must be higher than the stored one, otherwise 409. A document that does not verify is
  400. Every instance reads the stored document once a minute.

## Fund

**`fund`** body: `session` and `items`, 1 to `PAY_FUND_ITEMS` entries (default 64), each `{did, kind, token}`:
`did` a `did:peer:2` DID, `kind` `in` or `ring`, `token` the base64url of one token. A frame the gate refuses, or
whose body is not of this shape, is `invalid` and nothing in it is spent. The account may send at most
`PAY_FUND_FRAMES_PER_MINUTE` `fund` frames a minute (default 10), otherwise `rate_limited`.

The reply is **`funded`**, body `{results: [...]}`, one word for each item, in order:

| Result | Meaning | Token burnt |
|---|---|---|
| `ok` | The mark was set. | yes |
| `already` | The DID already carries this kind of mark for the epoch. | no |
| `spent` | This token was spent before, for any DID. | already |
| `invalid` | Not a token of a listed key and an accepted epoch, or not signed, or of another challenge. | no |
| `gone` | The DID is not one the mediator holds, or is a whistle's own DID (answered alike, so a token cannot test whether a whistle is alive). | no |

- Each item is one atomic step in the store: check the spent set, check the mark, then add both. A token is spent only
  in the step that sets its mark, so `already`, `invalid` and `gone` never cost a token.
- After a lost reply, a client sends the same frame again. An item that had taken effect then answers `spent`, which the
  client treats as done: the mark stands.
- A store that fails part-way refuses the whole frame as `unavailable`. The items before the failure have taken effect,
  and a resend finds them `spent`.
- The funding rule, who funds which DID and when, is the client's. The mediator's own limits on it are the numbers
  above, `PAY_FUND_ITEMS` and `PAY_FUND_FRAMES_PER_MINUTE`, and the batch size `PAY_BATCH_SIZE` (1024).
- The apps fund on a refusal and then send the same frame again, once: a contact or group message, an invitation, its
  answer, a roster, a removal and a leave alike. A frame that goes to several members of a group funds all of those
  still waiting in one `fund`. The mark on a person who was removed, or on the members of a group that was left, is
  forgotten once that last frame is out, so it is not renewed.
- An invite DID is the exception, marked before anyone is refused: who answers it may have no token. A device with
  tokens marks the DIDs of its open invites when it makes one, when a session starts and when a batch arrives, for every
  month an answer may still come in. Invites never take the last quarter of a month's tokens. The mark is not renewed,
  unless the invite became a chat. The acceptor funds a refused answer like any other frame.
- A free contact may write while the pair exchanged a message in this month or the last. So that this holds without the
  subscriber writing first, a device that opens a session, holds one open while a month turns, or gets a batch marks its
  own DID in every chat and group with such traffic, and the peers it wrote to itself from that DID, unless they have a
  mark it knows of. A code this person scanned and that may still be accepted (8 days) counts as a chat with no peer:
  the accept comes to the own DID. The list comes from the chats, not from the marks. It keeps 32 tokens back, starts
  within ten minutes on the first day of a month and at once on any other, except after a batch (below), and leaves ten
  seconds between two frames. A linked device marks its own DIDs, as contacts write to each device.

### One token, one link

A token names nobody, but its bytes are the same wherever they are written. Shown on the main connection and then on a
mailbox's link, it would prove that both belong to one person. So **a token whose bytes were written to one link is never
written to another**. A link is the main connection or one mailbox's own.

| What came of the frame | The token |
|---|---|
| `ok`, `spent`, `invalid` | Gone. |
| `already`, `gone`, or the whole frame `rate_limited` | Kept for the link that showed it. That link uses it before a new one; no other link and no linked device ever gets it. |
| No answer, a lost connection, `unavailable`, or an answer that cannot be read | Stays set aside for the same DID, kind and link, and goes out again only there. |
| Never written | Free again, unless its link had shown it before. |

- After a restore a device has no marks in its database, and every mark it asks for is `already`. A mailbox then keeps one
  token for each DID of its chat, about two of the 1024, and uses them for its next marks. Nothing is burnt for it.
- When a mailbox is closed the tokens only it may show are ended.
- A spent or ended token keeps its row, with its bytes, at least until its month is over. A main device's `tokens` item may
  arrive twice, and the bytes are how a linked device knows a token it has used already.
- `pay_tokens` holds this with no new column: `reserved_kind` is `kind@link` while a token is set aside, and `@link` with an
  empty `reserved_did` once it came back. Only a token with neither was never shown.
- 1.0 gave a token back with no word of the link that showed it. It took the lowest id first, so this version takes the
  highest first, and those that 1.0 may have shown come last. A token that 1.0 had set aside is never sent again.

### When marks nobody waits for go out

A mark for a refused send, and that of an invite made in the last ten minutes, which may be on the screen, go out at once.
The others wait, because their timing would say something:

- **After a batch**: 1 to 6 hours, drawn at random when the batch arrives. The issuer and the store know the second of a
  purchase, and a burst of marks right after it would say whose account paid. The first tokens a main device gives a
  linked one count as a batch.
- **A mailbox's catch-up**: a time of its own, drawn once a month and kept for that mailbox. In the first week of a month
  it is within an hour, when everybody's mailboxes catch up. Once a batch has arrived in the month (a first purchase, a
  restore) only this person's do, so their times are counted from the end of the batch's wait. In the first week they are
  spread over 24 hours, because a contact without a subscription cannot send until the mark stands. After that week, batch
  or not, they are spread over up to 7 days, no later than the end of the month. If the link is down at that time nothing
  is dialled: the first link up after it sets the marks at once. A time that falls in a batch's wait, drawn before the
  batch came, is left to the first link up after the wait.
- **The renewal**: in the 7 days before a month starts the marks of this month are set for the next, for the chats with
  traffic in this month only, the latest first, up to 6 hours after the session opens. A mailbox's marks go on its own
  link, the first time it is up after a time drawn at random in that week. The renewal never waits for the catch-up.

The month is the mediator's: the one its session named, and the next one once its time has come by the mediator's clock,
which the app knows from the `Date` of the connection. Without that date the month of the session stands.

A month the issuer answered `already_issued` is remembered as used up and asked for again at most once a day, until a
batch comes or a new purchase, a restore or a typed code is there. While the device holds no batch of the current month
and something held pays on the first of the next, the app says that new chats, groups and calls work again from that day.
For a `code`, `family` or `apple` credential the issuer checks the entitlement before it answers so, so the answer lifts
a lapse. For a `play` credential it answers before it asks Google, so that one lifts no lapse. It does keep an account
from lapsing when another credential is answered `not_entitled` beside it: a person who pays is never called lapsed.

A device whose subscription lapsed asks the issuer about the store purchase and the codes it still holds once a day, as
neither tells the app when it is paid again. The free month's code is not asked about. A code the issuer refused when it
was typed is not kept, so that one has to be typed again.

## Refusal

NACK code **`payment_required`**, never with `retry_after_s`, for:

- a forward whose `next` has no `in` mark for the current or the previous epoch;
- a ring relay (`call-relay` carrying `wake: {"kind": "ring"}`) whose `next` has no `ring` mark for the current epoch.

A refused forward is not charged against any quota and not published. Senders that are whistle accounts and
organisation accounts are never refused, and a forward the mediator relays itself is never asked. A store that cannot
say whether a DID is marked is `unavailable`, never a pass.

A signal that is no ring is refused `not_callable`, the code every other refusal of the call relay already uses, unless
a call window is open between the two DIDs (below).

Session feature **`pay/1`** is listed for main accounts on both listeners, when `PAY_ENABLE` or `PAY_ENFORCE` is on.
It is never listed for a whistle session. The AUTH ACK session gains

    "pay": { "enforce": true, "epoch": "2026-12", "next_from": "2026-12-25" }

`epoch` is the month that is current, and `next_from` the first day tokens of the next month are accepted.

## Call window

An accepted ring (one that passed the `ring` mark and every other check) opens a window between the caller and the
callee DIDs for 12 hours. Any other call signal, in either direction between the pair, passes while the window is open
and is `not_callable` otherwise. So a free account can answer a call it was rung with, and cannot place one.

## Mediator state

All of it in Valkey, one Lua step for each `fund` item. `k_pay` is one more HKDF output of the mediator's limit keys.

| Key | Members | Expiry |
|---|---|---|
| `navia:paid:<epoch>` (set) | `hex(HMAC-SHA256(k_pay, "mark" 0x00 epoch 0x00 kind 0x00 DID 0x00)[..16])` | end of the next epoch + 2 days |
| `navia:spent:<epoch>` (set) | `hex(SHA-256(token input)[..16])`, the token input being its first 98 bytes | epoch end + 2 days |
| `navia:callwin:<hex HMAC-SHA256(k_pay, "window" 0x00 the two DIDs sorted)>` | a flag | 12 hours from the ring |
| `navia:crl:fnd1m:<hex HMAC-SHA256(k_pay, "fund" 0x00 queue)[..16]>:<minute>` | the account's `fund` frame counter | 2 minutes |
| `navia:pay:keys` | the signed keys document | none; replaced by a newer version |

No key or member holds a DID, a queue or a token. The mediator logs one counts line an hour (tokens spent, items for a
DID already marked, spent tokens, invalid tokens, items for a DID that is gone, forwards refused, rings refused,
windows opened, signals refused) with 1 to 4 shown as `<5`, and never a DID or a token.

## Configuration

| Variable | Default | Meaning |
|---|---|---|
| `PAY_ENABLE` | off | List `pay/1`, serve `fund`, read and publish the keys document. |
| `PAY_ENFORCE` | off | Refuse forwards and rings that have no mark. Implies `PAY_ENABLE`. |
| `PAY_LAST_MONTH_MARKS` | on | Let an `in` mark count in the month after its own. Off, marks count and are kept for their own month only. |
| `PAY_BATCH_SIZE` | 1024 | Tokens in one issue batch. The keys document must name the same. |
| `PAY_FUND_ITEMS` | 64 | The most items in one `fund` frame (at most 256). |
| `PAY_FUND_FRAMES_PER_MINUTE` | 10 | `fund` frames an account may send in a minute (at most 600). |

## Issue

`POST /v1/issue` on the issuer. A client reaches it in the order onion service, then bridges, then clearnet.

    {"credential": {"kind": "code", "value": "..."}, "epoch": "2027-01", "request": "<base64url>"}
    -> {"response": "<base64url>", "paid_through": "2027-03-01"}

- `kind` is `code`, `play` or `apple`; a code's identity at the issuer is the SHA-256 of its UTF-8 `value`.
- `request` is the base64url (no padding) of exactly `batch` concatenated `TokenRequest`s of 259 bytes. `response` is the
  same encoding of the blind signatures, 256 bytes each, in the same order. At the default batch of 1024 that is
  259 KiB up and 256 KiB down for each credential and epoch.
- `paid_through` is the first day not paid for, shown by the app as the plan's end date. It is only in a 200, and a retry
  gets the same date while the issuer's reply cache still holds the reply. A family slot reply carries `"0000-00-00"`,
  which a client reads as absent, so a member never learns the organiser's date.
  The app keeps it in encrypted preferences only; it is never logged or sent on.
  For a `code` credential the exact string `9999-12-31` means no end: the app remembers which kept code said it, not the date, and names the plan Personal, with no end date, while that code stays entitled.
- The issuer is idempotent: it stores the SHA-256 of the request for each (credential, epoch). The same bytes are signed
  again (blind signing is deterministic for a blinded message), other bytes are `already_issued`. A client stores its
  blinding state before it sends. A request belongs to the one credential it was sent under: it is reused only for that credential, and any other credential is shown freshly blinded bytes.
- Entitled when the credential's paid-through date is after the later of today and the first day of the epoch, and today
  is not earlier than 7 days before the epoch starts.

| Status | `error` | Meaning |
|---|---|---|
| 400 | `bad_request` | Malformed, a wrong batch size, token type or key id, an epoch with no key, or an unsignable message. |
| 403 | `not_entitled` | Unknown, revoked, or not paid for the epoch. |
| 425 | `too_early` | More than 7 days before the epoch, or a family slot whose organiser has not been store-checked for the epoch or is not paid for it yet, until 31 days after the organiser's recorded paid-through date (`not_entitled` after that). The client keeps its request, holds the epoch for 6 to 12 hours, sets no lapse and asks again. |
| 409 | `already_issued` | Other bytes were already signed for this credential and epoch, or the family's 1 + 4 batches for the epoch are used. |
| 429 | `rate_limited` | More than 8 requests for one credential in a minute. The app retries after a minute. |
| 503 | `unavailable` | No keys loaded, a verifier not available, or a store error. |

## Free month

A build with no store (the foss flavour) lets a person start a free month. The play build and the desktop never do: the
path, the work and the client exist only in the foss flavour, and the other builds bind no free month.

`POST /v1/trial` on the issuer, reached like an issue (onion `/pay/v1/trial`, plain network `/v1/trial`):

    {"h": "<64 lowercase hex>", "nonce": 134013}
    -> 204

- `h` is the hex SHA-256 of a code of the install's own: base64url, no padding, of 16 random bytes. The code is never
  sent here. The issuer keeps the hash as a credential of kind `code`, paid through today + 30 + 7 days (the app treats
  the refusal of next month's batch as the end and asks 7 days early, so the tokens work 37 to 67 days, by calendar
  epochs). Only `h` and `nonce` cross the wire.
- The work: SHA-256 of `nyx-trial-pow/1`, `h` and the decimal nonce must start with at least 22 zero bits. A weaker
  proof is a 400 `bad_request` that names `pow_bits`; the app solves for that many (at most 28) and sends again.
- A repeat of a known `h` answers 204 and changes nothing, so a lost answer is sent again. The route is not there when
  the issuer's `TRIAL_DAYS` is unset: 404.
- Vector: code `AAECAwQFBgcICQoLDA0ODw`, `h` `5d2611d5a4dd2b40b277dfdb5ecf5b49819150d7d5c62f4eef960cb0c24db20c`, at
  16 bits the first nonce is 134013 and the digest `0000b014106d89bd4dc787aa85b6be8037c6e2f8686ec8f4ec9f0a09011dfc3d`.

On the device:

- The tap keeps the code in the encrypted preferences and returns at once: setup goes on to Home. A job in the
  application's scope solves on one background thread and sends. On a 204 it stores the code as a `pay_codes` row of
  kind `trial`, then asks the engine to issue, which goes through the credentials like any renewal and retries a limit.
  No row exists before the 204, so the engine never offers the issuer a code it does not know.
- A 429, a 5xx, no route, or a lock keeps the code and the solved nonce and tries again after 10 to 60 minutes. The
  wait is made in steps of at most a minute, each measured on the wall clock because a delay stops while the device
  sleeps, and a date more than 60 minutes ahead is pulled in. A new connection ends a wait that is over and tries at
  once. A 404 drops the code and hides the offer until the app restarts. The work, a lost network and a
  refusal never hold up setup or the pay session.
- The row is the mark that the month was started: it is never dropped, travels with a backup and a transfer, and a
  restored install is not offered the month again. Every build reads the row, so a backup restored on the play build
  shows the free month and not a bought plan. A linked device is never offered it; its tokens come from the main
  device.
- A real code entered later is tried first and the free month's code last. The engine stops at the first credential
  the issuer signs, so the issuer sees the free month's code only when no real code was signed, and a mistyped or
  refunded code that stays stored does not hide it. The end is the lapse every plan has: the status ends, the banner and the gates show, and the app keeps no date.
- Once per install is the claim. Another month costs a new account or a patched build.

## What each party learns

| Party | Learns | Never learns |
|---|---|---|
| Issuer | A hash of the credential, its paid-through date, which epochs were issued, a Tor exit | A DID, an IP, how many tokens are spent, or on what |
| Mediator | That an account presented valid tokens for some DIDs, and which DIDs are funded this month | Which purchase, store account, code or organisation paid |

The mediator sees which account funds a DID and writes first, so it can guess that the account holds tokens. Nothing
links that to a purchase and nothing of it is stored. A store's record says when a purchase happened, and a live
mediator sees when an account first funds a DID, so with few subscribers whoever holds both could match the first
purchase by time. Tokens are bearer: a modified client can fund any DID, so the batch size, not secrecy, bounds sharing.

## Test vectors

`vectors/issue.json` in `nyx-pay` (branch `feat/paddle-seats`) holds a signed keys document, the issuer's test key and four
tokens with their requests, blind signatures and blinding state, a four-token request and response, and a
1024-token request and response. The mediator's tests run its keys-document verification, its token verification and
`fund` against it, with a test directory key and nothing secret. The RFC 9474 appendix A.3 vector checks the signature
primitive.
