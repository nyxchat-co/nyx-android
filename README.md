# Nyx Android

Android client of Nyx, a chat app on DIDComm v2 with a pairwise Olm ratchet, an encrypted local store
and an optional Tor route. Kotlin, Jetpack Compose, Hilt, Room on SQLCipher, OkHttp. The crypto and
DIDComm core is Navia (`com.nyx:navia`), a Rust library bound with UniFFI.

The app is on Google Play and the App Store.

Nyx has no accounts, phone numbers or analytics. An identity is a set of DIDs; the PIN opens a key vault
that holds the database and Navia keys.

## Documentation

| File | Read it for |
|---|---|
| [ARCHITECTURE.md](ARCHITECTURE.md) | Layers, where things live, Navia, the inbound pipeline, the ratchet, Tor |
| [SECURITY.md](SECURITY.md) | PIN, key vault, duress PIN, hidden chats, pinning, forward secrecy, post-quantum |
| [DEVELOPMENT.md](DEVELOPMENT.md) | Setup, build, adding a feature, changing Navia, CI, signing, releases |
| [TESTING.md](TESTING.md) | Test layout, conventions, gates |
| [docs/reproducible-build.md](docs/reproducible-build.md) | Rebuilding the release APK and comparing it |
| [docs/protocols/](docs/protocols) | Wire protocols the app speaks: [whistles](docs/protocols/whistles.md), [groups](docs/protocols/groups.md), [attachments](docs/protocols/attachments.md), [push](docs/protocols/push.md), [calls](docs/protocols/calls.md), [pay](docs/protocols/pay.md), [word codes](docs/protocols/word-codes.md) |
| [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) | Licences of bundled third-party assets |

## Build and test

JDK 17 and the Android SDK are required (`compileSdk` 36, `targetSdk` 36, `minSdk` 26, so Android 8.0 and newer). Navia is not built here: Gradle downloads its prebuilt AARs from the release assets of the `navia` repository. Create `local.properties` and `.env` as
[DEVELOPMENT.md](DEVELOPMENT.md) describes.

```bash
./gradlew assemblePlayDebug
./gradlew :app:spotlessCheck :app:testPlayDebugUnitTest   # the gate before a pull request
./gradlew connectedAndroidTest                            # on a device or emulator
```

Unit tests run on the host JVM against fakes, because the native Navia library cannot load there.

## Desktop app

`:desktopApp` is the desktop client (Compose Multiplatform on the JVM) for macOS, Windows and Linux. It shares
`:app` with the Android client and takes Navia from the same release assets, with the natives of your host system.

```bash
./gradlew :desktopApp:run                  # start it
./gradlew :desktopApp:test :app:desktopTest
./gradlew :desktopApp:packageDeb           # packageDmg on macOS, packageMsi on Windows
```

## Contributing and security

Read [CONTRIBUTING.md](CONTRIBUTING.md) before you open a pull request; it includes the contributor licence agreement. Report vulnerabilities to security@nyxchat.co, as [SECURITY.md](SECURITY.md) describes, not in a public issue.

## Licence

GNU Affero General Public License, version 3 only (`AGPL-3.0-only`); see [LICENSE](LICENSE) and [NOTICE](NOTICE). The names and logos are not covered by the licence; see [TRADEMARKS.md](TRADEMARKS.md). Third-party material keeps its own licences, listed in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
