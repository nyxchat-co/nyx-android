# Nyx Security Documentation

## Reporting a vulnerability

Send reports to **security@nyxchat.co**. Do not open a public issue for a security problem.

This address takes reports for all of Nyx: navia, navia-didcomm, the Android and iOS apps, the
mediator, the organisation gateway and the website.

Please include:

- what is affected (repository and commit, or app version and platform);
- what an attacker gains;
- steps or a proof of concept that reproduce it;
- whether anyone else knows.

If the report contains sensitive details and you want to encrypt it, say so in a first message
without the details and we will agree on a channel.

### What to expect

- An acknowledgement within 3 working days.
- A first assessment within 10 working days: whether we can reproduce it and how severe we
  think it is.
- Updates as the fix progresses, and a note when it ships.
- Credit in the release notes and the advisory, under the name you choose, unless you prefer
  none.

We ask for up to 90 days before public disclosure, less if a fix ships sooner. If we need
longer we will say why and agree a date with you. If a problem is being exploited, we will
publish as soon as users can protect themselves.

There is no paid bounty programme at present.

The policy is also published at <https://nyxchat.co/en/disclosure/>, and the machine-readable contact is at <https://nyxchat.co/.well-known/security.txt>.

### In scope

- Breaks of confidentiality, integrity or authentication of messages, attachments, calls or
  whistles.
- Anything that links a whistle to a user's main account, device or network address.
- Ways for the mediator or the organisation gateway to learn more than the whitepaper says
  they can.
- Bypasses of the app lock, the duress PIN, hidden chats or backup encryption.
- Memory-safety and parsing bugs in navia, navia-didcomm and the apps that are reachable from
  the network or from a peer.
- Remote code execution, authentication bypass or data exposure on Nyx servers.
- Errors in the whitepaper or the protocol specification that overstate a protection.

### Out of scope

- Attacks that need a rooted, jailbroken or already-unlocked device, beyond what the
  whitepaper states about them.
- The limits the whitepaper already lists (for example metadata visible to the mediator,
  cooperative deletion, no post-quantum authentication), unless you show they are worse than
  described.
- Denial of service by volume, spam, and social engineering of staff or users.
- Findings in third-party services (push providers, the Tor network, app stores). Report those
  upstream; tell us too if Nyx uses them unsafely.
- Missing hardening headers or best-practice notes with no demonstrated impact.

### Rules for researchers

- Test with accounts and devices that are yours. Do not read, change or delete other people's
  data.
- Do not send whistles to real organisations for testing. Do not attempt to identify a source.
- Do not degrade the service: no load tests, no flooding of the mediator, the relay or the
  onion service.
- If you reach data that is not yours, stop, do not keep it, and tell us.
- Give us the time above before you publish.

If you follow these rules in good faith, we consider your research authorised, we will not
bring or support legal action against you for it, and we will say so if a third party does.

**No independent audit has taken place yet.** An external review of the cryptography is planned. Its report will be linked here when it exists.


## Security Architecture Overview

Nyx implements defense-in-depth security with multiple layers of protection:

```
┌─────────────────────────────────────────────┐
│         Application Security Layer           │
│  • App Integrity Checks                      │
│  • Root Detection                            │
│  • Anti-Tampering                           │
└─────────────────────────────────────────────┘
┌─────────────────────────────────────────────┐
│        Authentication Layer                  │
│  • PIN-based Authentication                  │
│  • Biometric Authentication                  │
│  • Progressive Lockout                       │
└─────────────────────────────────────────────┘
┌─────────────────────────────────────────────┐
│         Data Security Layer                  │
│  • Encrypted Local Storage                   │
│  • Secure Key Management                     │
│  • Memory Protection                         │
└─────────────────────────────────────────────┘
┌─────────────────────────────────────────────┐
│        Message Layer                         │
│  • DIDComm authcrypt + sealed sender         │
│  • Pairwise double ratchet (Olm)             │
└─────────────────────────────────────────────┘
┌─────────────────────────────────────────────┐
│        Network Security Layer                │
│  • Certificate Pinning                       │
│  • Mediator dial policy                      │
│  • Optional Tor route                        │
└─────────────────────────────────────────────┘
```

## Authentication Security

### PIN Protection

#### Implementation
The PIN is never stored, in any form. The key vault (`data/crypto/KeyVault`, the file
`nyx_keyvault.bin`) holds the SQLCipher passphrase and the Navia seed, 32 random bytes each, drawn
at PIN setup and wrapped under a key-encryption key (KEK). The KEK is derived from the PIN with
Argon2id and an HMAC-SHA256 under `AndroidKeystorePinMacKey`, a non-exportable Keystore key
(signing only, StrongBox when the device has one, no user authentication, so the PIN screen can
use it). On Android 9 to 11 and from Android 15 a new vault's key is also usable only while the
device is unlocked; on Android 12 to 14 it is made without that restriction. A vault whose key has the
restriction moves to a key without it on Android 12 to 14, and on other versions once the Keystore
refused its key on an unlocked phone; the move runs at unlocks with the PIN, not with a fingerprint,
so while a step of it is due the login shows the PIN pad before the fingerprint prompt, for up to
five such unlocks. From Android 15 the Keystore keeps its own note of whether the phone is locked, and a
fingerprint unlock under a window over the lock screen can leave that note wrong: the system is then asked
for the phone's own PIN or pattern, which corrects it, and the vault keeps its key. The old key stays until the vault is erased. A PIN is right when its KEK opens the vault's
AES-GCM PIN block: the GCM tag is the check.
A PIN is exactly six digits and the salt is in the vault header, so the Argon2id output of all 10^6
PINs can be computed anywhere: neither the PIN's length nor the Argon2id cost protects it. What does
is that each guess needs one HMAC under this device's Keystore key, which never leaves the hardware
(StrongBox when the phone has one, else the TEE; generation is retried once on StrongBox before the
TEE is used, and a key the Keystore reports as software-only is logged as a security event).
Whoever copies the vault off the device cannot search the PINs offline. Guesses through the app also
meet its attempt counter and lockout. Code running as the app on an unlocked, compromised phone can
still drive the Keystore key itself, one guess per Keystore call, and try all 1,000,000 PINs in
hours, and under a key without the unlocked-device restriction while the phone is locked too; the
lockout does not stop it, and the key is not bound to user authentication. Binding it was
weighed and refused: it would put the system credential or a biometric in front of every unlock, do
nothing on a phone with no secure lock screen, destroy the key (and the vault) when the lock screen
is removed or a fingerprint is enrolled, and, inside an authentication window, still not slow the
app's own code down.
If the Keystore key is lost while the vault remains, the vault can no longer be
opened: every unlock is denied, without counting an attempt, and only clearing the app's data
recovers. Logs carry fixed text only.

The vault is the only key source. A device with no vault that holds a database, old Keystore
aliases or a finished setup is treated as a fresh install: it is wiped and the app restarts on
the Welcome screen.

#### Security Features
1. **Six-digit PIN** (`PinPolicy`): the keypad is the only input, and a PIN is checked at its sixth
   digit. The Argon2id parameters (`PinKek`) are tuned for it.
2. **Key vault**: the data keys are wrapped under a PIN-derived KEK bound to a Keystore key; a
   third, always-present slot holds the duress PIN (see "Duress PIN")
3. **Progressive lockout** on failed attempts:
   - 5 failed attempts → 1 minute lockout
   - 10 failed attempts → 5 minutes lockout
   - 15 failed attempts → 30 minutes lockout
   - 20 failed attempts → 1 hour lockout
   - 25+ failed attempts → 24 hours lockout
4. **A lockout on a monotonic clock** (`PinAttemptManager`, `MonotonicClock`): the deadline is
   `SystemClock.elapsedRealtime` plus the boot count, so a changed date or time zone neither
   shortens nor extends it. After a reboot (a new boot count) the full duration of the lockout
   runs again from the first read of the new process, conservatively, since the time spent off
   cannot be measured. Each attempt is written with `commit()` before the vault is asked, so
   killing the process mid-check cannot hand back the guess; an attempt the check could not
   decide (the vault unreadable, the Keystore key lost) is refunded. The lockout covers the
   fingerprint prompt as well.
5. **The PIN again before the keys leave**: creating a backup, sending to another phone and
   turning biometrics on each ask for the PIN (`PinStepUp`), however fresh the unlock is, and
   no earlier PIN counts. The check is the login's own (`ValidatePinUseCase`), so every wrong
   PIN counts toward the same attempts and lockout. Closing the prompt drops the pending action;
   a backup's recovery phrase is made only after the right PIN.
6. **The lock closes the keys of a process that cannot run a timer**: the deadline timer is a
   coroutine, so `onStop` also arms a system alarm (`AppLockAlarm`, `setAndAllowWhileIdle`,
   delivered to a non-exported receiver) at the same deadline. The system starts or unfreezes
   the process, the lock runs, and the session close zeroes the data keys, drops the SQLCipher
   passphrase and connections (`DatabaseLock`), and closes Navia. In Doze it may arrive late,
   never early; every entry point also checks the deadline before it uses a key.

#### Vault layout

`nyx_keyvault.bin` under `noBackupFilesDir`, big-endian, fixed length (`KeyVaultFile`):

```
magic "NYXKV2"(6) | flags u8 | argon m_kib u32 | argon t u8 | argon p u8 | pinSalt[16]
| pinNonce[12]    | pinCt[80]     64 key bytes + the GCM tag, AAD = header with the flags zeroed
| bioIv[12]       | bioCt[80]     zero-filled when the biometric flag is clear, AAD = magic + bioIv
| duressNonce[12] | duressCt[80]  random bytes when no duress PIN is set, AAD = PIN AAD + "duress"
| duressMark[32]                  random bytes when no duress PIN is set, or the "moved" mark below
```

There is no reader for the earlier `NYXKV1` layout: nothing was live, and a vault of the old length
or magic reads as unverifiable.

### Duress PIN

A second PIN (Settings -> Security -> Duress PIN) that, typed where a PIN is checked, erases Nyx on
this phone for good and starts the app on Welcome as if newly installed. It is a wipe, not a decoy
profile: a decoy would need a second identity registered with the mediator and push at the moment
of duress.

#### How it is checked

- The duress slot is the vault's third block and is always present, the same size, random bytes
  when no duress PIN is set. Nothing on disk says whether one is set: no flag in the header, no
  preference, no database column, no marker file. `duressMark` is an HMAC, under a key derived from
  the data keys, over the slot, so "is one set" is readable only with the keys in the `KeyGate`
  (`KeyVault.duressPinSet`, asked only after a PIN step-up). When the vault's move to another
  Keystore key turned a duress PIN off, the same field holds an HMAC under a second such key until
  the notice about it is confirmed (`KeyVault.duressPinDropped`); without the data keys it is random
  bytes like the rest. The notice shows only in a session where the PIN was typed.
- One PIN check (`KeyVault.unlockLocked`) is the only path for the login, the step-up, change PIN
  and the duress screen. It does one Argon2id run and one Keystore MAC, expands two keys from them
  by HKDF (`nyx-kek-v1` for the PIN block, `nyx-duress-v1` for the duress block) and always tries
  both AES-GCM opens, with no return between them, so the work does not depend on the PIN or on
  whether a duress PIN is set. If both ever opened, the real PIN wins.
- The attempt counter and lockout treat the duress PIN as any PIN: the attempt is on disk before
  the vault is asked, the duress PIN is not checked while locked out, and its attempt is neither
  refunded nor reset.
- The duress PIN is six digits like the PIN and must differ from it. It is derived
  like any PIN and refused when its key opens the PIN block, so strings that NFKC-normalise to the
  same PIN count as equal.
- Biometric unlock never reads the slot and cannot return a duress result. While a PIN lockout runs it is
  refused too (`BiometricVaultImpl`: no prompt is prepared and no vault opened), so the fingerprint cannot
  walk around a lockout; the login screen offers the PIN pad, and the fingerprint comes back when the lockout ends. A biometric cannot
  set, change or remove the duress PIN: the step-up is PIN only. At every other PIN prompt (step-up,
  change PIN, the duress screen itself) the duress PIN wipes, since it is the same code path.
- Every write of the slot re-verifies the real PIN in the same critical section, except the one
  that follows a confirmed notice, which replaces random bytes with others. A PIN change, or the
  vault's move to another Keystore key, always turns the duress PIN off (its block is bound to the
  salt, which both redraw) and the app says so; a notice that was closed without a confirmation comes
  again, and a PIN change says it too. The vault is device-bound and never in a backup, so a restored
  device has none.

#### What happens when it is typed

1. Inside the vault's critical section, before the check returns: both Keystore KEK MAC keys
   (`nyx_kek_mac_key` and `nyx_kek_mac_key_unbound`) are deleted, then the biometric wrap
   key, then the vault file is overwritten with random bytes, deleted, and its temp file with it. The
   SQLCipher database, `navia.db` (both
   keys live only in the vault), the attachments (ciphertext) and the encrypted preferences (their
   master key is a Keystore entry) are unrecoverable from this point, even if nothing after it runs.
2. `DuressWipe`, on the application scope and not cancellable: the key gate closed; the session
   closed the way the lock closes it, locally (`onLocked`, bounded wait for its close); the traces
   in the system (`DeviceTraces`: notifications, scheduled jobs, the lock alarm, document grants,
   and from API 33 a request to revoke the granted runtime permissions); the wipe (`DeviceWipe`:
   every directory of the app including `app_*` such as the WebView's, then every Keystore entry),
   or the system's own `clearApplicationUserData` if the wipe throws; then the restart on Welcome,
   always last, with no note of an erase.
3. No network call of its own: no logout (it would send a push unregister), no Firebase call. The
   mediator keeps waking the install, but a wake at an install that holds no token, no
   registration and no device push key (a fresh install and an erased one alike) posts nothing and
   writes nothing (`PushWakeHandler`). The path writes no log line and leaves no marker.
4. The PIN check and the response are one unit that its caller's cancellation cannot split
   (`SecurityRepositoryImpl` runs the vault call and what follows it under `NonCancellable`): a
   step-up dismissed or a lock fired once the vault is destroyed still ends in the erase.

#### Limits

- A watcher sees the app restart on Welcome right after the PIN. What is guaranteed is unrecoverable
  data and app-private state equal to a fresh install, not an invisible transition. At a step-up
  the login screen may flash before Welcome while the session closes (up to a few seconds), and a
  large attachment store makes the delete take seconds; nothing pads either.
- With biometric unlock on, a forced fingerprint opens the app and the duress PIN never comes into
  play; the duress PIN screen says that the fingerprint skips it. Biometrics are not turned off by setting a duress PIN (an open product question).
- The system keeps what the app cannot erase: the install date, usage statistics, runtime
  permissions below API 33 (on 33 and later the revocation is applied when the app leaves the
  foreground or its process ends, so until then a granted permission stays granted), and the
  account and push token that stay registered at the mediator. Those keep waking the install; the
  wake handler posts nothing for it.
- Plaintext files are deleted and not crypto-erased: `noBackupFilesDir/tmp` (voice and camera
  media), `cacheDir/export` and the WebView directory. Flash may keep their blocks until reuse.
- Wiping at an open session (step-up, change PIN, the duress screen) can race a writer that
  recreates a file between the delete and the end of the process; the next start wipes again when a
  database file or the setup flag is back.
- Not done on purpose: a decoy profile; deregistering at the mediator or Firebase; keeping the
  duress PIN across a PIN change; turning biometrics off when a duress PIN is set; an erase after
  N wrong PINs; clearing the clipboard; iOS (it must use the same construction: slot always
  present, one KDF run, the HKDF info split, the mark under the data keys).

### Hidden chats and the secret code

A chat, a group or a whistle can be hidden (long press, select, Hide). A hidden conversation is
left out of the chat list, the Whistles list, the recent contacts, the contact list, message search,
the storage screen and the unread badge. It is shown again only by the hidden list, which the
secret code opens: four to eight digits typed in the chat list's search.

- **Where the code lives.** Nowhere in the clear. The `hidden_code` table (one row) holds a random
  16-byte salt and `tag = HMAC-SHA256(HKDF-SHA256(data keys, info "nyx-hidden-code-v1"), salt || code)`,
  made by the key vault (`KeyVault.hiddenCodeTag`, `HiddenCodeTagger`). The tag cannot be made or
  tested without the data keys: it needs an unlocked session, and a duress unlock, which destroys the
  keys, leaves nothing a copy of the row could be matched against. The vault file is neither read
  nor written to make a tag. A PIN change keeps the code, since the data keys do not change.
- **How a query is checked.** Every non-blank query typed in the search is asked, whatever its
  shape, on the same debounced stream as the three searches (people, messages, conversations). The
  repository reads the row, or a per-process random stand-in when none is set, makes exactly one tag
  and compares it in constant time, so a wrong code, a missing code, a missing key and a plain word
  do the same work. Those three searches never see the answer: a wrong code behaves exactly like
  a search that matches nothing. A right code only adds one row, "Hidden chats", above the results;
  an edit of the query drops it at once, and so does closing the search.
- **Guess budget.** Up to 20 distinct wrong digit-strings of the code's length are answered per
  unlocked session (the same wrong guess again does not count, a word does not count). After that
  every query answers false, the right code included, until the app locks. Setting a new code gives
  the budget back. The count is in memory only. Nothing about a match or a miss is logged.
- **The reveal.** The hidden list is open only while `HiddenReveal` says so, in process memory:
  tapping the row sets it; showing the chat list again, the app lock or the end of the process clears
  it. The hidden list closes itself the moment it ends. Nothing about it is written anywhere.
- **Setting the code.** Settings -> Security -> Secret code (PIN step-up first), or the first Hide
  with none set (PIN step-up, then the sheet that sets one; the code and that first hide are one
  transaction). With a code set, Hide asks the code, not the PIN. The Settings row reads the same
  whether a code is set or anything is hidden.
- **Hide and the hidden note.** The prompt that Hide opens is a one-field code sheet; a wrong code
  or a dismissed sheet closes it with nothing hidden and no message. Tapping Note to self when that
  note is hidden opens the same sheet, and only the right code opens the chat (the chat stays out of
  the lists). With no code on this install (a restored archive, see below) the note asks the PIN
  and the sheet that sets a code instead, then opens. Both draw on the guess budget of the search:
  once it is spent, the right code also just closes the sheet until the app locks. An account has
  one note: a hidden note is found again by the chooser, never replaced by a second one.
- **Notifications.** A message in a hidden conversation, a whistle included, posts the neutral chat
  notification ("New message"): the shade, the text and the screen it opens say nothing of a
  whistle or a hidden chat. Its unread count is left out of the badge.
- **Backup and transfer.** `hidden_code` is not exported: the tag is made under this install's data
  keys, which an archive does not carry. The `is_hidden` flag of a conversation travels, so a restored
  hidden chat stays hidden on every surface; with no code it is revealed by none until a new code is
  set. The close of open whistles before a device transfer includes hidden ones.
- **Duress.** The duress erase empties `databases/`, which holds `hidden_code` and every hidden
  conversation with the rest of the SQLCipher file, and erases the keys the tag depends on.
- **Limits.** A wake for a hidden whistle still opens the Whistles tab, because the push wake path
  does not read the flag (it posts the neutral notification, and the tab is the screen a whistle
  wake targets). Someone who holds an unlocked phone and knows the code sees the hidden chats; the
  budget slows guessing on an unlocked phone and does not replace the PIN. The prompt a Hide opens
  shows whether a code is set (a code sheet, or the PIN pad), and a code sheet on Note to self shows
  that a hidden note exists; whoever holds the unlocked phone can see both. Not done on purpose: a
  decoy list, a per-chat code, a code longer than eight digits, exporting the code.

### Biometric Authentication

#### Implementation
The biometric is a second wrap of the vault's data keys, not a stored secret: `AndroidBiometricKeyWrap`
uses a Keystore key that needs a `BIOMETRIC_STRONG` authentication for every use
(`setUserAuthenticationParameters(0, AUTH_BIOMETRIC_STRONG)` on API 30+). `BiometricsRepositoryImpl`
offers the prompt only when `canAuthenticate(BIOMETRIC_STRONG)` succeeds.

#### Security Considerations
- Only BIOMETRIC_STRONG authenticators allowed
- Falls back to PIN if biometric fails
- Biometric data never leaves device

## Network Input Limits

A peer-supplied pin counter (`at`) more than 24 hours ahead of the receiver's clock is refused, and a pin
already parked beyond that bound is skipped when the newest is chosen, so no peer can park a counter nobody can
overtake (`PinRules.MAX_AT_AHEAD_MS`). A call body is measured in UTF-8 bytes against its limits, and a call
frame with no `age_ms` counts as too old to ring.

The socket's reader thread hands every frame to a pipeline, so what it holds is bounded
(`ARCHITECTURE.md`, "Mediator socket"): a frame over 5 MiB (the mediator's cap and a quarter again) closes
the socket with 1009 and queues nothing, and a pipeline holding 1 024 frames or 8 Mi characters
drops the next frame, unACKed, and closes the socket with 1013. The mediator redelivers a dropped
delivery after the reconnect, so a burst costs a reconnect, not memory.

## Data Protection

### Encryption at Rest

#### Database Encryption (SQLCipher)
```kotlin
// The SQLCipher key is a random 32-byte value held by the key vault, loaded into the KeyGate
// when the PIN opens the vault. SessionOpenHelper hands it to SQLCipher in raw-key form,
// x'<64 hex digits>', built byte by byte (rawKeySpec)
val factory = SupportOpenHelperFactory(rawKeySpec(keyGate.dbPassphrase()))
Room.databaseBuilder(context, AppDatabase::class.java, "nyx_encrypted.db")
    .openHelperFactory(factory)
    .build()
```

**Key source**: the key is drawn at random at PIN setup, so there is no salt and no
derivation of our own. The raw-key form `x'<64 hex>'` also skips SQLCipher's PBKDF2-HMAC-SHA512
(256,000 iterations per connection open, which held a JNI critical lock for about 65 ms); the key
is already 256 random bits, so nothing is lost. It is wrapped in the key vault, and no key exists before a PIN.

**A damaged or foreign file**: a database that this build cannot read, or that is damaged, is never
deleted or replaced. The PIN is refused a session, the key is zeroed again, and the login says why.
Damage that a query meets later locks the session at once.

#### SharedPreferences Encryption
```kotlin
val masterKey = MasterKey.Builder(context)
    .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
    .build()

val encryptedPrefs = EncryptedSharedPreferences.create(
    "secure_prefs",
    masterKey,
    context,
    PrefKeyEncryptionScheme.AES256_SIV,
    PrefValueEncryptionScheme.AES256_GCM
)
```

#### What is readable before the PIN

`UserPreferences` opens without a PIN, so it holds only what the login screen and the app lock
need: the setup flag (the start destination), the biometrics choice and how many logins put the PIN
before the fingerprint (the login layout), the PIN attempts and the lock timeout (checked before a
PIN), and the language and theme the login is drawn in. The rest is device state: transport and download settings, the restore markers, the device
epoch, the DID the release probe is sent to (never advertised) and the directory rollback floor.

The display name, avatar and mediator DID are the `account` row of the SQLCipher database, so a
process nobody unlocked, a push wake included, cannot read them. Every reader
(`UserRepositoryImpl`, `MediatorDidRepositoryImpl`, the backup settings) gets the key gate's refusal
while the keys are closed, and the dial that mints a DID when there is none mints nothing then.
The login greeting is the time of day with no name. A backup carries the three in its settings
record under the keys they always had (`display_name`, `avatar`, `my_did_for_mediator`).

### Key Management

The vault (see "PIN Protection") is the only source of the SQLCipher passphrase and the Navia seed.
Other keys are derived from them or live in the Keystore:

- The ratchet pickle key is `HMAC-SHA256` of the database passphrase under the label
  `nyx/ratchet/pickle-key/v1`, and is dropped at the lock.
- The hidden-chat code tag is made under a key HKDF-derived from the data keys (see "Hidden chats").
- Small preference stores (`SecurityPreferences`, `UserPreferences`) use `EncryptedSharedPreferences`
  (AES256-SIV keys, AES256-GCM values) under an `AES256_GCM` `MasterKey` in the Keystore.
- The PIN MAC key and the biometric wrap key are Keystore entries (see "PIN Protection").

## App Integrity Protection

### Root Detection

`RootDetector` runs seven checks: root packages, `su` binaries, build properties (`ro.debuggable`,
`ro.secure`), writable system paths, test keys, the `su` command and Magisk files. Confidence is 0 with
no hit and rises with the number of hits (`AppConstants.Security.RootDetectionConfidence`).
`SecurityManager` turns it and the integrity result into a threat level. A low level shows nothing, a medium
one shows a warning the user can accept, and a high or critical one shows a warning whose only way on is to
leave the app. Nothing erases data. Acceptance is per finding, and a tool inside the app or a debugger is
asked about again at every start.

### Anti-Tampering

`AppIntegrityChecker` runs five checks: package name, debuggable flag, hooking frameworks, emulator and
debugger. A failed package name check is CRITICAL. A hooking framework, a debugger or a debuggable build is
medium on its own; an emulator alone is low, and two or three failures raise the level.

There is no signature check and no installer check. A repackaged APK under the original package name
passes, so these checks give no tamper detection against a determined attacker, and the app does not claim
any.

## Message Encryption: Forward Secrecy

Every message between peers is encrypted twice. The outer layer is the DIDComm envelope (authcrypt
inside an anoncrypt to the peer, inside an anoncrypted forward to the mediator), which proves the
sender DID. The inner layer is a pairwise double ratchet (Olm, `vodozemac`, pinned in Navia): the
body of every peer frame is a `navia-ratchet/1.0/msg`. It covers 1:1 chats, groups (a pairwise session
between each pair of group DIDs, no group key) and whistle threads, between Android, iOS and the
organisation gateway's web app. The code is `data/ratchet/` (`ARCHITECTURE.md`, "Ratchet").

### What it gives

- **Forward secrecy.** Each message has a key of its own, deleted after use. Whoever later obtains a
  device's keys, a DID's static key or a session's state cannot decrypt the messages already sent
  in that session, whether they recorded them on the wire or took them from the mediator's queues.
- **Post-compromise security.** Whoever copies a session's state once, and does not keep control of
  the device, loses the ability to read after a message has crossed in each direction (the next
  turn of the ratchet uses a secret that was never in the copy). Receipts turn the ratchet too, so a
  member who only reads still recovers.

### From when

- The first messages of a conversation go out as pre-key messages. For a chat or a group, that is the
  invite or the invite's accept, which already is a round trip. For a whistle, the source's queued
  first messages carry content in the pre-key flight, so they depend on the organisation's side having
  deleted the one-time keys, the X25519 key and the ML-KEM key together ([whistles](docs/protocols/whistles.md), "Messages, receipts and the ratchet").
- Forward secrecy and post-compromise security apply in full after the first round trip.

### Where it stops

- **Stored history is not covered.** The messages in the app's database are protected by the
  database encryption and the PIN (above), not by the ratchet. A device that is unlocked, or whose
  database key is taken, gives up its history.
- **The newsroom archive.** For a whistle, the organisation keeps the thread sealed under its vault
  keys at the gateway, and the thread's ratchet state with it. A compromised seat or vault key reads
  that archive whatever the ratchet did. The claim is forward secrecy for messages in transit and on the
  relay, not for the organisation's archive.
- **Metadata.** The ratchet hides none: the mediator still sees which account forwards to which
  queue, when and how much.
- **Impersonation.** A stolen DID static key lets the thief send frames as that DID (an `init`) from
  then on. It gives no access to earlier traffic.
- **Post-quantum: message content, not authentication.** See "Post-quantum" below.

### Post-quantum

- **Hybrid handshake.** A session starts with three X25519 exchanges and one ML-KEM-768 encapsulation to a
  one-time ML-KEM key in the peer's bundle, combined with HKDF-SHA-256 over the whole transcript. An
  attacker has to break both X25519 and ML-KEM-768 to recover the session.
- **Harvest now, decrypt later.** A recording of the handshake and of everything sent under it stays
  closed to a future quantum computer. There is no classical-only session mode, so nothing can be
  downgraded.
- **The ratchet after the handshake is hybrid too (navia 5.0.0, envelope version 3).** Every message
  is sealed under the Olm layer and, inside it, under a key from a post-quantum chain, and a tag keyed
  from that chain covers the whole envelope. The chain is fed by a sparse ML-KEM-768 ratchet whose
  roles swap each epoch. It is designed so that a conversation recovers from a copied state, also
  against a quantum attacker, after about two exchanges. Until the first epochs complete, the
  post-quantum protection is that of the handshake. A peer that sends envelope version 2 is refused,
  so there is no downgrade to the classical ratchet.
- **Review status.** The composition of the two ratchets is ours and has not yet had an outside
  cryptographer's review, so the claim is "designed to", not "proven to". The construction is in
  navia's `SECURITY.md` and `docs/POST_QUANTUM.md`.
- **QR codes and links.** The code holds a SHA-256 fingerprint `kh` of the peer's ML-KEM key, not the
  key. The app fetches the key from the mediator and refuses any key that does not hash to `kh`, so the
  mediator cannot swap it. The mediator learns that a one-time public key was stored for one of an
  account's DIDs and that another account asked for it; it learns no owner beyond the DID.
- **Whistles.** The thread DID's bundle carries its own ML-KEM key in the accept. Every accept is padded
  to the 16 384 rung, so its size reveals nothing about the organisation's name or auto-reply.
- **Not covered.** Identity keys, DIDs and the signed directory are classical, and there are no
  signatures, so a quantum attacker could impersonate a party in the future. Metadata is unchanged.

### Backup and restore

The session state is never in a backup or a transfer: `ratchet_accounts`, `ratchet_sessions` and
`ratchet_peers` are not exported (`ExportScope.EXCLUDED_TABLES`). A restored device
therefore has its conversations and none of their sessions. It mints a new account for each of its
DIDs and sends `init` with reason `restored` to every direct peer and group member. Each peer drops
its old sessions with this device and starts a new one, and sends again what this device had not
received: its messages that are not `DELIVERED` and under 30 days old, at most 500 per peer, and
everything newer than the backup's last message. Until the peer is next online, newer messages do not
arrive, and a message this device writes meanwhile waits for a session (`SENDING` in a chat,
`AWAITING_SESSION` in a group, for at most a week) instead of failing. A whistle is never part of a
backup, so a restore leaves no whistle to reset.

A backup file is keyed by a recovery phrase: 12 words of the BIP-39 English list, 128 bits from
`SecureRandom` plus a 4-bit checksum, made fresh for each file after the PIN step-up and never
stored. The words, lowercase and joined by single spaces, go through Argon2id into the archive key,
and the checksum lets a restore refuse a mistyped phrase before it opens the file or runs the
derivation; about one wrong word in sixteen still passes it and meets the wrong-phrase error.
The phrase is held as word indices and wiped when the backup is saved or the screen is left. Its
Copy button puts it on the clipboard marked sensitive and clears it after 60 seconds if it is still
there, on a timer that does not survive the process.

## Linked Devices

An account runs on one main device and at most four linked devices. Each device has its own DIDs,
ratchet sessions and keys, and no key is copied between them.

- **History.** A linked device takes the message history from the main device straight over the local
  network, never over a server. The code a camera would read comes over the pair of the two devices,
  so no digits are compared.
- **Copies the main device keeps.** A received message that a sender did not send to a linked device,
  and what another linked device did, wait in the main device's encrypted database until they have
  left for that device, for at most 30 days. Deleting or expiring the message removes the copy.
- **A level raised to Maximum.** A linked device writes a chat from a mailbox of its own, made only
  for a chat added after the link or for one the person asks for ([mailboxes](docs/protocols/mailboxes.md)).
- **A removed device.** It is told to erase itself, and the main device closes its DIDs at the mediator
  with closings the device signed for each of them while it was linked. Contacts learn of the removal
  behind your next message to them, so that it sends them no notification. Said to be lost or stolen,
  a device is closed and every contact told at once. At Maximum its chats on mailboxes are closed only
  then, because the mediator can tell from it that they belong to one person.

## Calls

- **A declined call.** A decline is not told to the caller or to a group. The server that carries the
  connection may still infer it from when the phone goes offline.
- **The account's other devices.** At the Standard level a decline, or a group call joined, is told to
  the account's other devices so that they stop ringing. The mediator can then tell that a call was
  declined on an account with several devices ([calls](docs/protocols/calls.md), "Handled on another device").

## Network Security

### Certificate Pinning

#### Implementation
Pins live in `CertificatePinningConfig`: `MEDIATOR_CONFIG` (the mediator host) and `PAY_ISSUER_CONFIG` (the token
issuer host), each with the four roots its Let's Encrypt certificate may chain to (ISRG Root X1, X2 and Roots YE,
YR). They are applied to the shared OkHttp client in `NetworkModule`.

#### Mediator socket
A release build dials the mediator WebSocket only over `wss`, and only when a pin of the OkHttp client
names the host of `BASE_URL_WEBSOCKET` (`MediatorDialPolicy`). OkHttp's pinner passes a host that no pin
names, so without this rule a host that lost its pins would be dialled with the system trust store alone.
A refused attempt is retried like any failed dial and logged to the security channel. A debug build pins
nothing and dials a local mediator.

`assembleRelease`, `bundleRelease`, `packageRelease`, `packageReleaseBundle` and `signReleaseBundle`, and each of them
named for a flavour (`assemblePlayRelease`, `bundleFossRelease` and so on), run `verifyReleaseMediatorUrl` first, which fails the build when `BASE_URL_WEBSOCKET` (from `.env`, or
`-PBASE_URL_WEBSOCKET`) is blank, not a `wss` URL, or not at the `domain` of `MEDIATOR_CONFIG` in
`CertificatePinningConfig.kt`. A release that would never connect is not built.

A release client pins every pin of every config with no date filter, and `PinnedHostGuard` refuses a request
to any host no pin names before a connection opens (OkHttp's pinner alone passes such a host). Only a debug
build installs `LoggingInterceptor`. The connectivity check asks the mediator's `/health` over that client and
no third party.

#### Pin Rotation
Re-verify the root set when Let's Encrypt announces a new root, and before any release after
2035-06-04, when ISRG Root X1 expires (`CertificatePins`). Pins carry no dates. `DEVELOPMENT.md`, "Certificate pins", shows how to recompute one.

## Screen, Keyboard, Clipboard and Link Defaults

- **Tapjacking.** `MainActivity` and every secure dialog window set `filterTouchesWhenObscured` on the decor view
  (`TapjackProtection`); from API 31 they also call `Window.setHideOverlayWindows(true)` (permission
  `HIDE_OVERLAY_WINDOWS`).
- **Keyboard.** A whistle composer always sets `IME_FLAG_NO_PERSONALIZED_LEARNING` and turns autocorrect off. An
  ordinary chat composer does the same only when Settings > Privacy > "Incognito keyboard" is on (default off).
  Both are requests a keyboard may ignore.
- **Clipboard.** Text the app copies carries `ClipDescription.EXTRA_IS_SENSITIVE` (API 33+) and the same key as a
  plain string on older releases (`SensitiveClip`).
- **Link previews** are off by default; nothing is fetched until the user turns them on in Settings > Privacy, and
  never in a whistle.
- **Notifications.** A whistle message shows the neutral "New message": no organisation name, no preview.
- **No screen lock.** A phone without a PIN, pattern or password gets a warning card at the end of onboarding and a
  persistent warning row in Settings > Security. It warns and blocks nothing.
- **Organisation logos** are fetched by `OrgLogoFetcher` only: through Tor, to the mediator's onion service, on the
  directory's own isolation key (the same path as the signed directory and the refresh before a whistle opens, none of
  which touches the pinned clearnet client), no redirect, at most 256 KiB, JPEG or PNG only, and the app image loader
  has no disk cache. The logo URL is still checked against the mediator origin before the path is asked for.

## Logging Security

### Automatic Sanitization

`Logger.sanitize` runs over every message and redacts PINs, passwords, tokens, DIDs, key-sized hex
blobs and message bodies. `redact` (`LogRedaction.kt`) cuts an identifier to its first 12 characters.
Release builds strip `Log.d/v/i` call sites (`proguard-rules.pro`).

### Security Event Logging
`Logger.security(tag, message)` writes to `Log.w` under the tag `SECURITY_<tag>`, so release builds keep it.

## Memory Protection

### Sensitive Data Handling

The key gate hands out copies of the data keys and the caller zeroes them.

## Security Checklist

### Before Release
- [ ] All API keys removed from code
- [ ] Certificate pins updated and valid
- [ ] ProGuard rules configured
- [ ] Debug logging disabled
- [ ] Backup disabled in manifest
- [ ] Network security config proper
- [ ] All TODOs addressed

### Security Testing
- [ ] Root detection tested on rooted device
- [ ] Certificate pinning tested with proxy
- [ ] App tampering detection verified
- [ ] Encryption verified with database inspector
- [ ] Memory dumps checked for sensitive data
- [ ] Log output reviewed for leaks
