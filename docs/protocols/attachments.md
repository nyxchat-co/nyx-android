# Attachments

> The wire format is specified in section 9. Attachments and blob grants of the [protocol specification](https://github.com/nyxchat-co/navia/blob/main/docs/protocol.md). This page covers what the Android app does with it.

Images, voice notes, video and files travel in direct chats, groups and whistle threads. The bytes never go inside
a chat message: the sender encrypts them into a blob, uploads it to the mediator's relay and sends a small
descriptor message that carries the key. The mediator stores ciphertext it cannot read, and the same protocol is
shared by the organisation gateway.

Types are under `https://didcomm.org/`. Every peer message is authcrypted and ratcheted like any other, and the
receiver acts only on an authenticated sender that belongs to the conversation the frame resolves to. Bodies are
JSON objects with no timestamps (an app clock is a fingerprint); unknown members are ignored.

## Messages

| Type | Direction | Body |
|---|---|---|
| `navia-media/1.0/attachment` | sender to recipient | the descriptor |
| `navia-media/1.0/fetch-status` | organisation to source, whistle threads only | what became of each item |
| `navia/1.0/blob-upload`, `blob-download`, `blob-delete` | client to mediator | control frames, only on a connection whose session lists `blob/1` |
| `navia/1.0/blob-upload-grant`, `blob-download-grant`, `blob-deleted` | mediator to client | direct mediator frames |

## What a whistle organisation takes

Between peers there is no capability exchange: every build handles every kind, a descriptor goes to every member of a
group, and a receiver refuses what it cannot take. Only a whistle organisation states what it takes, in the
`features` and `attachments` members of its accept: `features` (a list of names; `attachments/1` means the
organisation handles everything below) and `attachments` with `send` and `receive` (subsets of `image`, `video`,
`voice`, `file`) and `max_bytes`, the largest `padded_size` it accepts. The source keeps the value per thread
(`whistle_features`). An item may be sent only if the value lists `attachments/1`, the kind in `receive` and a
`padded_size` within `max_bytes`; otherwise the attach control is hidden. The source sends no capabilities of its own.
Calls are not a capability here: whether a DID can be called is the mediator's `callable` flag.

## Descriptor: `navia-media/1.0/attachment`

Body: `v` (1), optional `text` (a caption, 1 000 characters as sent), `items` (1 to 10), optional `timer` and
`view_once` (one image or video, no text, direct chats and groups only, never whistles). An item has:

| Member | Rule |
|---|---|
| `kind` | `image`, `video`, `voice` or `file` |
| `media_type` | `image/jpeg` or `image/png` for a still image, `image/gif`, `image/webp` or `image/apng` for an animated one, `video/mp4`, `audio/mp4`; any `type/subtype` for a file, as a claim only |
| `blob` | 22-character base64url id minted by the mediator |
| `alg` | `nyx-blob-1` |
| `key` | base64url of 32 random bytes, fresh per blob |
| `digest` | base64url SHA-256 of the whole uploaded object |
| `size`, `padded_size` | true plaintext length; padded length, at most 104 857 600 |
| `width`, `height` | required for image and video, hints only (the decoded header wins) |
| `duration_ms` | required for voice (at most 30 min) and video |
| `thumb` | optional JPEG of at most 2 048 bytes and 128 px, omitted in groups over 32 members |
| `waveform` | optional, 1 to 100 amplitude bytes, voice |
| `filename` | files only, sanitised |

Senders keep the serialised body to 24 576 bytes (dropping thumbnails, last first); receivers accept 65 536. The
receiver checks, in order: the common rules, the body shape, every item (one bad item drops the whole message,
ACKed, no row, no receipt), then stores `REFUSED` for any item whose kind it does not receive, and stores the
message and attachment rows in one transaction. Only then does it send `delivered`, before fetching a byte.
Downloads are scheduled outside the handler.

Filenames are sanitised by the sender and again by every receiver: NFC, remove control, format and default-ignorable
characters, replace `/ \ : * ? " < > |` with `_`, trim whitespace and dots, replace an empty or reserved Windows
stem with `file`, keep at most 128 code points and 255 bytes. A name is never used as a path; local files are named
by a random id. "Save to device" takes the extension of the sniffed type.

## Blob format `nyx-blob-1`

`object = header (72 bytes) || chunk_0 || ... || chunk_n-1`. The header is `NYXB`, version `0x01`, chunk exponent
`0x10` (64 KiB), two reserved zero bytes, a 32-byte random `salt` and a 32-byte `commitment`.

```
PRK        = HKDF-Extract(salt, key)                (HMAC-SHA256)
K_enc      = HKDF-Expand(PRK, "nyx-blob-1/enc", 32)
commitment = HKDF-Expand(PRK, "nyx-blob-1/commit", 32)
```

The plaintext is padded with zero bytes to `padded_size`, then cut into 64 KiB chunks, each sealed with AES-256-GCM
under `K_enc`, nonce `00 00 00 || final_flag || u64_be(index)` (the flag is `01` on the last chunk only), and the
72-byte header as associated data. Every chunk adds 16 bytes of tag, so the object length is
`72 + padded_size + 16 * max(1, ceil(padded_size / 65536))`. The commitment, checked before any chunk is opened,
stops one ciphertext opening under two keys (the AES-GCM "invisible salamander").

Padding follows a ladder of 44 classes: 65 536, then four per octave (1.25, 1.5, 1.75 and 2 times a power of two)
up to the 100 MiB cap. The mediator grants an upload only at one of these exact object lengths.

**Copies of one file.** At Maximum, each copy of a file that goes to several chats, and each file encrypted again from
this device's own copy (a forward, a send again), is padded to the class of its size or to one of the two above it, drawn
at random, so that the copies do not all ask the mediator for the same `ct_size`; a
receiver accepts any `padded_size` not below `size`. No class above the cap is drawn, and a photo of at most 10 MiB stays
at most 10 MiB, so that it still downloads by itself. A limit remains: the copies are at most half as large again as each
other and follow one another by seconds, so whoever watches several mailboxes can still suspect that they belong together.
A file near the cap, or a photo near 10 MiB, has fewer classes to draw from, and a file picked for one chat only is not drawn.

The receiver checks, in order: the downloaded length, the header and commitment, every chunk under its expected
final flag (which rejects truncation, extension and reordering), the SHA-256 against `digest`, and that all
padding bytes are zero. Only then is the item `AVAILABLE`. Playback may stream once the header and chunk checks
pass; a failure at the end deletes the file and marks the item `CORRUPT`. `blob_fixture.json`, committed
byte-identical in the app and the gateway, holds positive and negative vectors.

## Mediator control frames and transport

All requests are control frames from the socket DID to the mediator, with the connection's `session` nonce.

- `blob-upload` carries `ct_size` (the exact object length, one of the 44 values) and `transports` (the app sends
  `["relay"]`). The grant returns `blob` (an id only the mediator can mint), `transport: "relay"`, `url` of the
  form `/blob/v1/<handle>`, a 32-byte `token`, `valid_for` 86 400 and `retention_days` 30.
- `blob-download` returns `ct_size`, a token valid for 30 minutes, and `expires_in` (the time to deletion, rounded
  to whole days). The relay serves at most `ct_size` plus one 8 MiB chunk per token; after that, or on expiry,
  the client asks for a new grant.
- `blob-delete` is allowed only for the uploading account, is idempotent (`gone` counts as deleted), and counts as
  one download grant of zero bytes.

The handle is minted per grant and is never the blob id, so request lines join no upload to its downloads. The
client accepts a grant's `url` only if it matches `^/blob/v1/[A-Za-z0-9_-]{22}$`, resolves it against the pinned
mediator origin (the onion host for whistles and for "Use Tor for all chats"), and follows no redirect. Every
transfer in every conversation is `relay`; a client may list other transport names, and no mediator serves them.
The blob client is its own OkHttp instance with the pins and no logging interceptor, and blob ids, handles, keys,
digests, URLs and tokens are never logged.

```
PUT /blob/v1/{handle}   Authorization: Bearer <token>   Content-Range: bytes <a>-<b>/<ct_size>
GET /blob/v1/{handle}   Authorization: Bearer <token>   Range: bytes=<a>-<b>
```

Upload chunks are at most 8 MiB and a multiple of 256 KiB except the last. `308` means more bytes are needed
(`Range` reports what is persisted, so a resume queries `bytes */<ct_size>`), `201` complete, `401` bad or spent
token, `408` too slow (under 256 KiB in 30 s), `409` wrong offset, `410` session gone, `413` too large, and
`429` or `503` with `Retry-After`. The token travels only in a header. Responses carry no cookies or CORS headers.

## Lifetimes

- A blob lives 30 days from upload; the mediator sweeps hourly, answers `gone` for anything past that age, and
  deletes unfinished uploads a day and an hour after their grant.
- Blobs are not deleted after a fetch in direct chats and groups, because group members, outbox replays and
  redeliveries reuse them. The owner deletes early when the user cancels before the descriptor left, when the user
  deletes the message for everyone, and for a whistle source once the organisation reports `fetched`.
- A `FAILED` row replays through the outbox and reuses its blob while `uploaded_at + 30 days - 1 day` is still
  ahead; after that the items show "Expired before sending" and a resend creates a new message with a new upload
  and key. Forwarding a message with attachments is a new message: each item is re-read from this device's copy,
  re-encrypted under a fresh key and uploaded again.
- A descriptor can outlive its blob (queues have no TTL): the grant answers `gone` and the item becomes `EXPIRED`.
- Local copies stay until the user deletes the message or the conversation.

## `delivered` and `fetch-status`

`delivered` means the receiver stored the descriptor, not that it fetched the bytes. `fetch-status` is sent only by
the organisation side, from the thread DID, once per descriptor when every item is settled: `fetched`,
`refused` (policy, size or quota), `expired` or `corrupt`. The app never sends `fetch-status`: an answer timed by
an automatic fetch would tell a sender when the recipient had Nyx open and on which network.

## Limits

| Limit | Value |
|---|---|
| Items per descriptor | 10 |
| Image the sender produces | long edge 2 560 px (3 840 px at HD), at most 10 MiB; exactly 2 048 px in whistles |
| Animated image the sender sends as an image | at most 10 MiB, canvas at most 16 384 px a side and 50 MP |
| Video the sender produces | long edge 1 280 px (1 920 px at HD), fitted to 95 MiB, input at most 15 min |
| Image a receiver decodes | 16 MiB encoded, 16 384 px per side, 50 MP |
| Frame the app writes | 768 KiB; a chat text is capped at 196 608 bytes as serialised |
| Frame the app reads | 5 MiB |
| Onion socket frame | 256 KiB |

## On the device

- **Share to.** What another app shares (at most 10 items and a text) waits in memory while the user picks, behind the
  PIN; nothing of it is written to disk until it is sent or attached. A tap hands it to one chat, which opens with it in
  its composer. A long press (the screen reader's "Select") picks several instead, under the rules of a forward: at most
  10 chats, no whistle thread, a hidden note to self only after its secret code. Their button sends one message to each,
  with the items and the text as their caption, or the text alone, without a link preview. The sends start as a
  forward's do, below Maximum at once and at Maximum one chat at a time ([mailboxes.md](mailboxes.md)), and the app says
  that they started, or that nothing could be shared. The messages of all
  the chats, texts too, are stored in one transaction before the first is sent, so a closed or locked app loses none and
  the rest go out later as any stored message does; a share that is refused, that cannot be stored or that the lock
  overtakes before then still waits.
  **One source is prepared once**: when the first chat's item is `ENCRYPTED`, the same transaction gives each other
  `PREPARING` item of that source a copy of its ciphertext to be encrypted again from, so each chat gets its own file
  and key, and deleting one message or its chat takes nothing from another. A source is held by one preparation at a
  time, so passes that run side by side (chats with a mailbox have their own) read it once too. Preparation is a pass of its
  own beside the one that uploads, on every platform and in each mailbox chat's own loops, so a source that was just picked
  is read while an upload waits for the network or backs off; the upload waits for what is being prepared. The read grant on
  a shared item lasts as long as the app's window: it is needed until each item has been prepared once, however many chats
  take it, and an item not read by then fails as "Source no longer available".
- **Preparing.** Every still image is decoded and re-encoded (JPEG or PNG), and every video transcoded (H.264,
  AAC), so no source metadata survives. An animated GIF, WebP or PNG of at most 10 MiB is not re-encoded but
  sanitized (below) and sent as an `image` under its animated media type; a larger one goes as a file, as picked. `ContainerMetadataGuard` checks every produced
  file before encryption: JPEG against an allowlist of segments, PNG against forbidden chunks, MP4 for zeroed
  times and no `udta`, `meta` or `uuid` boxes. A failure sends nothing and shows "Couldn't prepare this item".
  Files are sent as picked, with a warning in a whistle about what survives inside them. Preparation runs while the
  app is visible; transfers run as background jobs and never dial.
- **Animated images.** An `image` item whose `media_type` is `image/gif`, `image/webp` or `image/apng` is an
  animation: there is no separate flag, because a still is always re-encoded to JPEG or PNG, so those three types
  only ever name an animation. The sender rewrites the bytes without decoding them. GIF keeps the header, the
  logical screen, the colour tables, graphic control extensions, image descriptors with their data, the
  `NETSCAPE2.0` loop extension and the trailer; comment, plain-text and every other application extension go.
  WebP keeps `VP8X` (with its ICC, EXIF and XMP flags cleared), `ANIM`, `ANMF` (reduced to its `ALPH`, `VP8` and
  `VP8L` parts), `ALPH`, `VP8` and `VP8L`; `EXIF`, `XMP ` and `ICCP` go. APNG keeps `IHDR`, `acTL`, `fcTL`, `fdAT`,
  `IDAT`, `PLTE`, `tRNS` and `IEND`; every other chunk goes. A canvas over 16 384 px a side or 50 MP, or a
  structure that breaks off, is refused. `width` and `height` are the canvas, `thumb` is the first frame.
  A receiver sniffs the bytes against the claim (GIF, WebP, or PNG for `image/apng`), rewrites them the same way
  before any decoder sees them, and plays them looping, in the bubble and in the viewer. On Android the app cuts
  the rewritten animation into one-frame GIF, WebP or PNG stills (an APNG's `fdAT` becomes `IDAT`, the CRCs are
  computed again), the isolated decoder decodes each still (`DecodeKind.ANIMATION_FRAME`, two frames ahead), and
  the app draws the pixels on a canvas with each frame's disposal and blend; a frame that is late or fails leaves
  the last good one. A GIF frame of 10 ms or less shows for 100 ms. A canvas over 4 MP shows only its first
  frame. iOS has no process to decode in: ImageIO plays the rewritten bytes, after it has agreed with the
  rewrite on the type, the canvas and a cap of 2 048 frames (`SECURITY.md`, iOS). With
  system animations off, the first frame shows under a play badge until it is tapped. An animation scrolled off
  screen is paused. In a whistle thread a source sends none from the photo picker, since an animation keeps the
  size of the screen it was made on; it can go as a file.
- **At rest.** The ciphertext is stored as it goes on the wire in `noBackupFilesDir/attachments/<random id>.nyxb`,
  outside backups; `key`, `digest` and `blob` sit in SQLCipher. Plaintext exists only in memory, in `tmp/` while a
  voice note or video is being made, and in `cacheDir/export` for ten minutes during an explicit open or share.
  Coil's disk cache is off for attachments. A sweep deletes unreferenced files at the first unlock.
- **Defaults.** Auto-download: voice always; images in a direct chat always up to 10 MiB `padded_size`, in a group
  only on unmetered networks; video and files never; whistle images only on a tap.
- **Hardening.** Checks run before any pixel or sample is allocated: descriptor caps, sniffing the decrypted first
  bytes, header dimensions. Inline rendering allows JPEG, PNG, the animated types above and MP4 only; a sniffed type that does not fit its
  kind shows as a file with "Content doesn't match its type". Received images and thumbnails decode only in an
  isolated process with no permissions, files or network (`IsolatedImageDecoderService`), which returns raw pixels
  over a pipe; a decode over 5 s fails. ZIP containers are classified from local file headers without inflating
  anything. Archives are never expanded.
