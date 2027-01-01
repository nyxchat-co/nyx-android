# Architecture

Clean Architecture with MVVM. `ui` (Compose screens and ViewModels) depends on `domain` (models, use
cases, repository interfaces), `data` implements the interfaces, and Hilt wires them. `domain` imports no
Android types, with a few marked exceptions; the `architecture/` tests fail the build when a layer reaches
across.

`app` is the library with all of it; `androidApp` is the thin application module that holds the Hilt
root (`NyxChat`), the signing, `google-services.json`, R8 and the release tasks.

```
app/src/main/java/com/nyx/nyxchat/
├── constants/   AppConstants (limits, timeouts), ErrorMessages
├── data/        Room and preferences, repositories, Navia, socket, ratchet, Tor, attachments,
│                backup, transfer, push, calls, security, network
├── domain/      models, repository interfaces, use cases, one package per feature
├── ui/          one package per screen or feature, theme, navigation
├── di/          Hilt modules (more sit beside the code they wire)
└── utils/       logging
```

## Data flow

```
User action -> ViewModel -> use case -> repository (interface) -> implementation -> store / socket
UI update   <- StateFlow  <- Result   <------------------------- domain model <---- response
```

Use cases return `Result` (`domain/model/Result.kt`) or a sealed result of their own.

A ViewModel extends `ui/base/BaseViewModel` when it uses `launchWithErrorHandling`. It keeps its
`MutableStateFlow` private and exposes one immutable `StateFlow` of a UI state data class, updated with `copy()`,
and a `SharedFlow` for one-shot events. A single async operation (save, delete, submit) is tracked as an
`OperationState` (`Idle`, `Loading`, `Success`, `Error`). ViewModels hold no `Context`, and state holds no resolved
text: only a string resource id or an enum, which the screen resolves.

## Where things live

| Concern | Code |
|---|---|
| PIN, key vault, lockout, duress | `data/crypto/KeyVault`, `data/security/PinAttemptManager`, `domain/auth` |
| Local database | Room on SQLCipher, `data/local/database/AppDatabase` (schema 38, exported to `app/schemas/`) |
| Navia | `data/navia/NaviaManager`, `NaviaRepositoryImpl` |
| Mediator socket | `data/websocket/`, below |
| Inbound handlers | registered by `domain/websocket/WebSocketInitializer`; each feature owns its handler under `domain/<feature>/handler/` |
| Pairwise ratchet | `data/ratchet/`, `domain/ratchet/` |
| Tor | `data/tor/` |
| Chat screen | `ui/chat/`: `ChatScreen` composes `ChatHeader`, `ChatMessageList`, `ChatComposerBar` and the sheets; `ChatViewModel` delegates to `ChatComposer`, `ChatAttachments`, `ChatVoice`, `ChatConversationActions`, `InChatSearch`, `ChatWindow` and `ChatMessageActions` over a shared `ChatSession` |
| Attachments | `data/attachments/` ([protocol](docs/protocols/attachments.md)) |
| Push | `data/push/` ([protocol](docs/protocols/push.md)) |
| Calls | `domain/call/`, `data/call/`, `data/call/webrtc/` ([protocol](docs/protocols/calls.md)) |
| Whistles, groups | `data/whistle/`, `domain/group/` ([whistles](docs/protocols/whistles.md), [groups](docs/protocols/groups.md)) |
| Backup, device transfer | `data/backup/`, `data/transfer/` |
| Mediator DID, display name, avatar | the `account` row of the database (`AccountDao`), so only the PIN opens them |
| Logging | `utils/logging/Logger` sanitises every message |

## Layers in practice

- **Use cases** are single operations, injected with `@Inject constructor`; the base is `domain/UseCase.kt`.
- **Repositories** are bound in `di/RepositoryModule.kt` and the other modules. None lets a DID, key or
  message body reach a log line.
- **Hilt** gives every long-lived object (`WebSocketManager`, `NaviaManager`, `TorController`) one
  `@Singleton`. Objects that must not build the database or load native code at process start come through
  `Provider` or `dagger.Lazy` (`AuthenticationStateManager`, `WebSocketLivenessMonitor`).

## Sessions

`AuthenticationStateManager` is the one place that opens and closes a session. `onSetupCompleted()` and
`onLoginSuccess()` open the key gate, initialise Navia through `NaviaInitializer` and dial the socket;
`onLocked()` and `onLogout()` end it, disconnecting the socket before Navia closes. Nothing else opens Navia
or the database at process start (`KeyFreeProcessStartTest`, `PrePinInjectionGraphTest`). A push wake, a ring
and the share target therefore work without keys until the PIN.

## Navia

Navia is the Rust library behind DIDComm, the encrypted key store, the ratchet engine and the Tor client. The
app consumes the published AARs `com.nyx:navia` and `com.nyx:navia-pt` (Snowflake and webtunnel) at the version
in `gradle/libs.versions.toml`; the Kotlin bindings and the native library must come from the same AAR or init
stops with an API checksum mismatch. `NaviaManager` owns the `DidComInterface`. The Navia seed comes from the
key vault, is zeroed after `open` and derives the store key; the store (`navia.db`) is in private storage.

- `packRouted` wraps a peer message in a forward to the mediator and returns an `ackId`; `packDirect` packs a
  frame for the mediator itself (AUTH, ACK, control, advertise, liveness). The `...IfOpen` variants never open
  Navia and throw `NaviaClosedException` when it is closed.
- `unpackIfOpen` proves the sender or throws: `SenderNotProven`, `Expired`, `NotYetValid` and
  `UnpackingException` are ACKed by their delivery id and dropped; store or runtime errors rethrow so the
  delivery is retried. A frame that fails never reaches a handler, and handler documents carry no proof field,
  so no handler checks a sender.
- `NaviaRepositoryImpl` maps `DidCommException` to `AppError`.
- Navia pads every frame to a rung of a size ladder inside `pack*`; the app does no frame padding of its own.
- JNA: the Navia AARs carry no POM, so no JNA comes with them; `app/build.gradle.kts` adds the JNA AAR. R8 keeps `uniffi.**`
  and `com.sun.jna.**`.

## Mediator socket

`WebSocketManager` orchestrates the connection. `MediatorSocketDialer` dials under `MediatorDialPolicy` (only
`wss` and only a pinned host in a release build). The mediator speaks first with a hello; `MediatorHandshake`
packs the AUTH. `FrameDecoder` and `InboundPipeline` receive, `MediatorSender` sends and awaits ACKs,
`LivenessProbe` and `WebSocketLivenessMonitor` keep it alive.

- A peer send is `SENT` only when the mediator ACKed the forward's `ackId`. A `rate_limited` NACK holds the send
  for the stated time and repacks it; `update_required` leaves the message `SENDING`; any other NACK, a timeout
  or a lost connection leaves the copy unsent for the outbox. `SendUnconfirmedException` marks a frame that was
  written with an unknown fate, so callers holding state a peer may act on keep it.
- A frame over 768 KiB is never written; a frame over 5 MiB closes the socket, and the pipeline holds at most
  1 024 frames or 8 Mi characters.
- `UpdateRequiredGate` raises a read-only state when the AUTH ACK's `min_client` exceeds the build or the mediator
  NACKs `update_required`; the chat list then offers Play's in-app update. `ClockFault` is raised when the
  mediator's own frames fail as `Expired` or `NotYetValid`.
- Delivered receipts go out batched, behind the next frame the user sends to the same sender; in a whistle
  thread after a random hold of 2 to 8 seconds (`DeliveredReceiptBatcher`). The queue is in memory.

## Inbound journal

`inbox_journal` is the dedupe and replay table, written by `InboundPipeline`. A frame is admitted by the
SHA-256 of its encrypted bytes (without the per-delivery `delivery_id`) and by (sender, message id). Rows go
`PENDING` to `DONE` after all handlers return, and only then is the delivery ACKed. A handler that throws
leaves the row `PENDING` and sends no ACK; the fifth failed run marks it `DEAD` and ACKs. `replayInbox` runs
every `PENDING` row at each session start, before the first frame of the new socket. Handlers are idempotent.
`DONE` and `DEAD` rows are pruned after 31 days. The journal is not exported.

## Ratchet

Every peer message is the body of a `navia-ratchet/1.0/msg` inside the DIDComm envelope (`data/ratchet/`).
`RatchetCrypto` wraps Navia's `RatchetEngine`; its pickle key derives from the database passphrase and drops
at the lock. `RatchetService` commits the session blob in the same transaction as the encrypt or the journal
admit. `RatchetSealer`, inside `packRouted`, is the choke point: only `navia-ratchet/1.0/init` and the whistle
`open` leave bare, and a pack with no session throws `RatchetNoSessionException`. The copy waits (`SENDING`, or
`AWAITING_SESSION` in a group, for a week) and `RatchetSessions.flushUntilCancelled` sends it once a session
exists. Handshake, forward secrecy and the post-quantum parts are in [SECURITY.md](SECURITY.md).

A QR code or link carries `rk: {ik, otk, caps, kh}` where `kh` is the SHA-256 of the one-time ML-KEM key. The
inviter stores the key on the mediator (`prekey-put`) and shows the code only after that is confirmed; the
scanner fetches it (`prekey-get`) and starts a session only if the key hashes to `kh`. A missing key, a
mismatch or a mediator without `prekey/1` is a permanent failure ("this code is no longer valid").

## Control frames

`chat-timer`, `reaction`, `message-edit`, `message-delete`, `pin` and `contact-confirm` are ratchet inner
messages applied by `domain/control/handler/`. `ControlFrameSender.resolve` files the proven sender under one
direct or group conversation; a whistle thread refuses them. Applied state lives in `message_reactions`,
`message_pending_ops` (parked, bounded), `message_tombstones` and `message_control_outbox`. Shared vectors are
in `app/src/test/resources/control_frames_fixture.json`.

## Tor

`data/tor/`. `com.nyx:navia` carries a second native library (Arti) with its own bindings; `navia-pt` is a
gomobile build of Snowflake and webtunnel only (no obfs4: Lyrebird is GPL-3). `TorController` owns the client
and its route (`start`, `stop`, `wipe`, `status`, `route`, `openPort(isolationKey)`): direct first, a bridge when
direct is judged blocked (`TorRouteWatch`, `TorRoutePolicy`; a session that has been ready is given longer);
nothing starts until a caller asks, and state
lives in `noBackupFilesDir/tor`. Two routes use it: each whistle account has its own socket over Tor, and the
setting "Use Tor for all chats" moves the main account's socket and blob transfers onto the onion route
(`MediatorRouteController`). Both share the onion hosts baked into the build (`OnionHosts`) and a
proof-of-work handshake (`PowSolver`). What the chats say while the main socket is not up over Tor is
`ObserveMainTorNoticeUseCase`, a count of the waiting (`TorWait`) that stays quiet about a short one. When it has
waited for minutes, `ObserveStandardOfferUseCase` offers Standard (a sheet), `SwitchToStandardUseCase` is its one
tap, and `ObserveStandardReturnUseCase` offers the way back above the chat list; the level moves only by a tap.
Details in [whistles](docs/protocols/whistles.md).

## Backup and device transfer

`data/backup/` writes an archive keyed by a 12-word recovery phrase through Argon2id (`ExportScope` lists the
tables left out, among them the ratchet, the journal, calls and whistles). `data/transfer/` moves the same
archive phone to phone over the local network after a QR pairing. A restored device has conversations and no
ratchet sessions; see "Backup and restore" in [SECURITY.md](SECURITY.md).

A linked device gets the account from the main device over the mediator, and the message history straight from it over the
local network, never over a server. `OwedHistory` brings it with nobody asking: as the last stage of the join and, where
the two did not meet then, in every open session until it is there once. With all chats over Tor, at Medium or Maximum,
it comes only when the person asks for it or comes to the setup screen that waits for it, one try for each time; the same
goes after a history that did not fit on the disk. A device that owes no history gets it by being linked again. `HistoryFiling` decides which rows are taken, so a history that
is filed again, or late, adds only what the device has neither shown nor deleted.

## Security in one paragraph

The PIN opens a key vault holding the SQLCipher passphrase and the Navia seed; the database, Navia store and
attachments are unreadable without it, and the lock closes the keys and Navia. Peer messages are DIDComm
sealed-sender with a pairwise Olm ratchet inside, started by a hybrid X25519 plus ML-KEM-768 handshake. The
mediator socket is pinned. There is no analytics. [SECURITY.md](SECURITY.md) is the reference.
