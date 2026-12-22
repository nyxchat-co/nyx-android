# Testing

## Layout

| Where | What runs | Use for |
|---|---|---|
| `app/src/test/` (about 900 files) | JVM, JUnit 4, Mockito Kotlin, Robolectric, `kotlinx-coroutines-test` | use cases, ViewModels, repositories, codecs, the socket pipeline, the key vault |
| `app/src/test/.../architecture/` | JVM source scans | layer imports, key-free process start, the Hilt graph before the PIN, the key gate's use, whistle isolation |
| `app/src/androidTest/` (`HiltTestRunner`) | device or emulator | the Keystore keys, SQLCipher and attachment crypto on real hardware, navigation |

The native Navia library does not load on the host JVM. Tests use fakes (`FakeNaviaStore`, `FakeRatchetCrypto`) and fixed vectors (`control_frames_fixture.json`, `blob_fixture.json` under
`app/src/test/resources/`, shared with iOS and the gateway; the ratchet and word-code vectors are under `app/src/fixtures/`). Anything that needs the real library or the
real Keystore is an instrumented test.

## Conventions

- One test per behaviour. Several inputs of one rule are a table test, not a copy per input.
- Names read as sentences in backticks: `` `should refuse a text over the byte budget` ``.
- Do not write a test that only checks a mock was called. Prefer a fake with real behaviour, and assert on
  the outcome.
- No sleeps. Use `runTest` and its virtual time; inject the clock and the dispatcher.
- A test of a security rule covers the refusal as well as the success: wrong PIN, expired frame,
  unproven sender, closed Navia.

## Running

```bash
./gradlew :app:spotlessCheck :app:testPlayDebugUnitTest  # the gate before a pull request
./gradlew :app:testPlayDebugUnitTest --tests "*.KeyVaultTest"
./gradlew connectedAndroidTest                            # needs a device or emulator
```

CI (`pr-validation.yml`) compiles, lints, runs `./gradlew check` and a dependency vulnerability check on
every pull request.
