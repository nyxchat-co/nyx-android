# Development

## Prerequisites

- JDK 17 (`sourceCompatibility` and `jvmTarget` are 17). In Android Studio, pick the embedded JDK or a JDK 17
  as the Gradle JDK.
- Android SDK: `compileSdk` 36, `targetSdk` 36, `minSdk` 26. No NDK: Navia ships prebuilt native libraries.
- Network access to `github.com`: the Navia AARs are release assets of `nyxchat-co/navia`, public, no account or
  token needed.

## Setup

```bash
git clone https://github.com/nyxchat-co/nyx-android.git
cd nyx-android
```

`local.properties`:

```properties
sdk.dir=/path/to/android/sdk
```

`local.properties` is read for `sdk.dir` and nothing else. Release signing
has its own file, `keystore.properties` (below).

Navia comes from the release assets of `nyxchat-co/navia` (`navia-<version>.aar`, `navia-pt-<version>.aar`),
through an Ivy repository in `settings.gradle.kts` that is limited to the group `com.nyx`. The release has no
POM, so `app/build.gradle.kts` requests each AAR as an explicit artifact. `gradle/verification-metadata.xml` pins
every dependency by SHA-256; for the two Navia AARs the values are taken from the release's `SHA256SUMS`. When
you bump `navia` in `libs.versions.toml`, replace the two values with the new release's.

A locally built navia: publish it to a Maven directory and pass `-PnaviaRepo=/path/to/dir`; that directory
replaces the Ivy repository. Its AARs must match the pinned checksums, or the build fails; to test a modified navia add `--dependency-verification=lenient`.

`.env` in the project root:

```env
BASE_URL_WEBSOCKET=wss://<mediator host>/ws
FIXED_MEDIATOR_DID=did:peer:<mediator did>
# Optional: onion addresses of the mediator for anonymous whistles, comma separated, live address first and
# the cold spare after it. Empty builds the app without a Tor path. verifyOnionHosts refuses anything that is
# not a version 3 address.
MEDIATOR_ONION_HOSTS=
# Optional: the token issuer's origin (default https://pay.nyxchat.co) and whether the code-entry field is shown.
# PAY_ISSUER_URL=https://pay.nyxchat.co
# PAY_CODE_ENTRY=true
```

`.env.example` lists the keys; copy it to `.env`.

`-PBASE_URL_WEBSOCKET` and `-PMEDIATOR_ONION_HOSTS` beat `.env`. `androidApp/google-services.json` (Firebase, for FCM)
is gitignored; without it the build still works and `FIREBASE_CONFIGURED` is false. The `foss` flavour never reads it.

## Building

```bash
./gradlew assemblePlayDebug      # debug APK
./gradlew installPlayDebug       # install on a connected device
./gradlew assemblePlayRelease    # release APK: R8 and resource shrinking on
./gradlew bundlePlayRelease      # AAB for Play
./gradlew assembleFossRelease    # release APK with no Google code in it
```

### Flavours

There are two flavours of one dimension, `distribution`, both with the application id `com.nyx.nyxchat`:

- `play` is the Google Play build and the default. Firebase push, Play Billing and Play's in-app update live in
  `app/src/play`.
- `foss` has none of Google: push goes through UnifiedPush or the in-app connection, the subscription screen offers
  only a code, and updates come from the app store that installed it. Its small stand-ins are in `app/src/foss`.
  `verifyFoss<BuildType>NoGoogleLibraries` fails the build when a Google library reaches its runtime classpath.

`assembleDebug` builds both. The unit tests run per flavour: `:app:testPlayDebugUnitTest` is the full suite,
`:app:testFossDebugUnitTest` runs beside it for what differs. APKs are named `app-play-debug.apk`,
`app-foss-release.apk` and so on under `androidApp/build/outputs/apk/<flavour>/<build type>/`; the bundle is
`androidApp/build/outputs/bundle/playRelease/app-play-release.aab`.

A release build runs `verifyReleaseMediatorUrl` first and fails unless `BASE_URL_WEBSOCKET` is a `wss` URL at the
host that `MEDIATOR_CONFIG` in `CertificatePinningConfig.kt` pins, so a release that could never connect is not
built.

## Navia

The app never builds Navia. It resolves `com.nyx:navia` and `com.nyx:navia-pt` at the one version in
`gradle/libs.versions.toml`. To change the Rust side:

1. Change the code in the `navia` repository (exports use the UniFFI macros; there is no UDL file).
2. Build the AAR locally with its `scripts/build-for-android.sh --package`, or release it by raising the version
   in `rust/navia-core/Cargo.toml` on `main`: the release workflow builds, verifies and publishes both AARs.
3. Raise `navia` in `gradle/libs.versions.toml`.
4. Adapt `NaviaManager`, then `NaviaRepository` and `NaviaRepositoryImpl` if the domain contract changed.

Shipped ABIs are `arm64-v8a` and `x86_64`. `useLegacyPackaging = false` keeps the native libraries uncompressed
and 16 KB aligned. Check what a build carries with `unzip -l androidApp/build/outputs/apk/play/debug/app-play-debug.apk | grep libnavia`.
Navia logs under the tag `NaviaManager`.

## Adding a feature

1. **Domain.** A model and a repository interface under `domain/<feature>/`, one use case per operation, each
   returning a `Result`. `domain/` imports no Android types; `DomainLayerImportsTest` and its siblings enforce it.
2. **Data.** The implementation under `data/`, bound in a Hilt module. Anything that touches the Navia store or
   the database must work with the app locked: take it through `KeyGate` and use the `...IfOpen` Navia calls
   where a closed Navia must stay closed.
3. **UI.** A `@HiltViewModel` exposing one immutable state as a `StateFlow` and events as a `SharedFlow`, and a
   Compose screen under `ui/<feature>/`. Register the route in `ui/Navigation.kt`.
4. **Text.** Every user-facing string is a resource in `res/values/strings.xml` with a translation in each
   `res/values-*` folder (de, es, fr, it, ja, ko, pt, ru, sr, zh, ar, fa); the `*StringsTest` classes check it.
   A ViewModel holds string resource ids or enums, never a resolved string.
5. **Icons.** Tabler glyphs, defined once in `ui/icons/NyxIcons.kt` and drawn with `NyxIcon`.
   `TablerIconsOnlyTest` fails on any `androidx.compose.material.icons` import.
6. **Tests.** See [TESTING.md](TESTING.md).

### Sensitive data

- Log through `Logger`, never `android.util.Log`. `Logger.sanitize` redacts PINs, DIDs and bodies, and
  `proguard-rules.pro` strips `Log.d/v/i` in release. Log a type name, never an exception message that can quote
  a DID.
- Key material comes from the key gate as a copy and is zeroed by the caller (`ByteArray.fill(0)`).
- Persisted values go through Room (SQLCipher) or the encrypted preference stores.
- No DID, key, token or message body in a log line, a notification or an exception text.

## Certificate pins

The app pins the mediator host (exact host, no subdomains) for the WebSocket and the blob relay, which share one
origin, and the token issuer host (`PAY_ISSUER_CONFIG`) with the same roots. The pins and their reasoning are in the KDoc of `CertificatePins` in
`data/network/security/CertificatePinningConfig.kt`. The four Let's Encrypt roots a certificate can end at are
pinned (ISRG Root X1, X2, Root YE, Root YR), not a leaf or an intermediate, because leaves renew about every 60
days and intermediates rotate without notice. Each pin is the base64 SHA-256 of a certificate's
SubjectPublicKeyInfo:

```bash
openssl x509 -in <cert>.pem -pubkey -noout | openssl pkey -pubin -outform der \
  | openssl dgst -sha256 -binary | openssl enc -base64
```

Re-verify the set when Let's Encrypt announces a new root, and before any release after 2035-06-04, when ISRG
Root X1 expires. Pins carry no dates. OkHttp enforces them in code; the build writes
`res/xml/network_security_config.xml` from `app/src/main/netsec/` and keeps cleartext off.

## Calls

Voice and video calls ([protocol](docs/protocols/calls.md)) are split like this:

- `domain/call`: `CallManager` is a pure state machine (events in, effects out); `CallController` and `CallVideo`
  are the only doors `ui/` uses.
- `data/call`: `CallRuntime` owns the manager and carries out its effects; `CallSignalSender` and
  `IceServersClient` talk to the mediator; `CallFrameHandler` reads the call lane; `CallMediaEngine` is the media
  actor over the `PeerLink` interface.
- `data/call/webrtc` is the only package that names libwebrtc (`livekit.org.webrtc`, from
  `io.github.webrtc-sdk:android-prefixed`). `CallMediaBuildTest` keeps it that way and fails on a STUN URL.
  R8 keeps `livekit.org.webrtc.**`.
- Telecom is `core-telecom` in self-managed mode (`TelecomCallAdapter`), a foreground service of types
  `phoneCall` and `microphone` (`CallService`), and a `CallActivity` over the lock screen with its own PIN step.
- Tests need no device (`FakePeerLink`). Camera and renderers run only on a device; calls do not work on the
  emulator without its virtual-scene camera and microphone.

## CI

- `pr-validation.yml`: on every pull request to `main`. Compile and lint, `./gradlew check`, the release
  `DirectoryTrustAnchorsTest`, and an OWASP dependency vulnerability check.
- `release-and-publish.yml`: on a change to `gradle.properties` on `main`, or by hand. Builds and signs the bundle,
  sends it to Google Play with the texts of `release-notes/`, and tags `v<VERSION_NAME>`.
- `security-update.yml`: weekly, refreshes the CVE database and scans.

Secrets, all in the `release` environment: `GOOGLE_SERVICES_JSON` (Firebase config); the four signing secrets
`RELEASE_KEYSTORE_BASE64`, `RELEASE_KEYSTORE_PASSWORD`, `RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD`; and
`PLAY_SERVICE_ACCOUNT_JSON`, the key of the account that uploads to Google Play. A pull
request needs none of them: it builds without Firebase and unsigned. The production mediator values (`PROD_WEBSOCKET_URL`,
`PROD_MEDIATOR_DID`, `PROD_MEDIATOR_ONION_HOSTS`) are not secrets, since they are inside every APK; they live in
`config/release.env`, which the release job writes into `.env`.

`hygiene.yml` runs on every pull request: `scripts/ci-hygiene.sh` rejects tracked files that belong to local tooling or
hold credentials, commit messages with a tool trailer, a changed export of the first release's schema and a database
version above it that has no migration in `Migrations.kt`, and gitleaks scans the tree with `.gitleaks.toml`.

It also runs the code rules in `scripts/ast-grep/rules` with [ast-grep](https://ast-grep.github.io); each has its test in
`scripts/ast-grep/tests`. Run them with `ast-grep test --skip-snapshot-tests` and
`ast-grep scan --error=unused-suppression`. A file that may break a rule is in the `ignores` of that rule, a single line has
`// ast-grep-ignore: <rule>` above it.

Runner labels come from the repository variables `RUNNER_LINUX_X64`, `RUNNER_LINUX_ARM64`, `RUNNER_MAC`,
`RUNNER_WINDOWS` and `RUNNER_LINUX_BWRAP`; a fork without them runs on GitHub-hosted runners.

The release job declares `environment: release`, which gives its secrets to `main` only and asks its reviewer before
the first step. The repository variable `PLAY_TRACK` names the track, `internal` when it is not set. `production` also
needs the account's permission to release to production in the Play Console.

## Release signing

The app is signed with an upload key generated once by the release owner and never committed. Play App Signing
holds the real app signing key; a lost upload key can be reset by Google, a lost app signing key cannot. Keep
the keystore and both passwords in at least two places.

```bash
keytool -genkeypair -v -keystore nyx-release.keystore -alias nyx -keyalg RSA -keysize 4096 -validity 10000
```

Locally, `keystore.properties` in the project root (gitignored, like `*.jks` and `*.keystore`) holds `storeFile`,
`storePassword`, `keyAlias` and `keyPassword`; the environment variables `RELEASE_KEYSTORE_PATH` and the three
other `RELEASE_*` values work instead, and the file wins when both exist. With a key, `assemblePlayRelease` produces
`app-play-release.apk`; without one it still succeeds with a warning and produces `app-play-release-unsigned.apk`.

For CI, encode the keystore with `base64` and store it with the three passwords as the four secrets above.
`setup-android-build` decodes it to `androidApp/release.keystore` and checks that the password and alias open it.
The release job checks that the bundle is signed before it goes to Google Play.

## Cutting a release

`VERSION_NAME` and `VERSION_CODE` in the root `gradle.properties` are the single source of truth, passed to
Gradle as `-PVERSION_NAME` and `-PVERSION_CODE`.

1. Raise both. `VERSION_CODE` must exceed the last uploaded build; `VERSION_NAME` must be new, since the workflow
   stops at a version that has a tag.
2. Write what is new in `release-notes/<language>.txt`, at most 500 characters each.
3. Merge to `main` and approve the `release` gate.
4. With `PLAY_TRACK` at `internal`, promote the version to production in the Play Console: a version code goes up only
   once, so the workflow cannot send the same version again. With `production` it is already there.
5. Press Publish once Google has reviewed the version. Managed publishing keeps it back until then.

How to rebuild a release and compare it: [docs/reproducible-build.md](docs/reproducible-build.md).

## Troubleshooting

- **Could not resolve com.nyx:navia**: a mismatch with `gradle/verification-metadata.xml` means the AAR is not
  the one the release published; offline, Gradle needs the AARs in its cache.
- **Navia init fails with an API checksum mismatch**: the Kotlin bindings and the native library come from
  different AARs, or `navia` in `libs.versions.toml` is not a published version.
- **Gradle sync fails**: check the JDK is 17.
- **Mediator connection fails**: check `BASE_URL_WEBSOCKET` and the pins.
- **Database Inspector shows nothing**: it cannot read SQLCipher. Debug builds add `LoggingInterceptor` to the
  shared OkHttp client; release builds do not.

## Before a pull request

```bash
./gradlew :app:spotlessCheck :app:testPlayDebugUnitTest
```

Update the docs a change makes untrue in the same pull request. After any non-trivial change, or one that
touches security, network, persistence or DIDComm, get a review before pushing.
