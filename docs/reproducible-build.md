# Reproducible build

This guide says what you need to rebuild the release APK and how to compare your build with the published one.
Read the last section first if you want the honest state: nobody has yet shown that two independent builds of
Nyx Android come out byte-identical, so this is a procedure to try and a list of what could stop it, not a
guarantee.

## What is published

Each release (tag `<VERSION_NAME>`) on GitHub carries `app-release.apk`, `app-release.aab` and their SHA-256 files.
The release workflow builds both from the tagged commit. Google Play delivers APKs it generates from the AAB and
signs them with its own key, so a phone that installed Nyx from Play does not hold the GitHub APK. The GitHub APK
is the artifact to verify.

## What you need

| Input | Value | Where it is set |
|---|---|---|
| Source | the tag `<VERSION_NAME>` of the app repository | the release page |
| JDK | Temurin 17 | `setup-android-build` (`java-version: 17`, distribution `temurin`) |
| Gradle | 8.13, through the wrapper | `gradle/wrapper/gradle-wrapper.properties` |
| Android Gradle Plugin | 8.13.2 | `gradle/libs.versions.toml` |
| Android SDK | platform 36 and the build-tools AGP selects | `compileSdk = 36` |
| Dependencies | the versions in `gradle/libs.versions.toml`, including the Navia AARs `com.nyx:navia` and `com.nyx:navia-pt`, release 6.2.1, checked against `gradle/verification-metadata.xml` | version catalog |
| Version | `VERSION_NAME` and `VERSION_CODE` from `gradle.properties`, passed as `-PVERSION_NAME` and `-PVERSION_CODE` | `gradle.properties` |
| Build configuration | `BASE_URL_WEBSOCKET`, `FIXED_MEDIATOR_DID`, `MEDIATOR_ONION_HOSTS` | `.env` or `-P` properties; they become `BuildConfig` fields |
| Firebase configuration | `androidApp/google-services.json` | the release workflow takes it from a secret |
| Signing | the upload key | secrets; you do not need it to compare |

The three build configuration values and the Firebase configuration are inside the published APK, so you can read
them from it: unzip the APK and read the `BuildConfig` class from the dex files, and `res/values` or the compiled
`resources.arsc` for the Firebase values. Rebuilding with different values gives a different APK.

## Build

```bash
git checkout <VERSION_NAME>
# local.properties: sdk.dir
# .env: BASE_URL_WEBSOCKET, FIXED_MEDIATOR_DID, MEDIATOR_ONION_HOSTS  (the published values)
# androidApp/google-services.json: the published Firebase configuration
./gradlew assemblePlayRelease --no-daemon \
  -PVERSION_NAME=<VERSION_NAME> -PVERSION_CODE=<VERSION_CODE>
```

Without a signing key the build produces `androidApp/build/outputs/apk/play/release/app-play-release-unsigned.apk`. That is what
you compare. The build is deterministic only if every input above is the same; in particular the Navia AARs must
be the ones the version catalog names.

## Compare

An APK signature changes the file, so a plain `sha256sum` of your unsigned APK will never equal the published one.
Compare the content instead.

1. **Copy the published signature onto your build.** `apksigcopier` (from the F-Droid project) takes the
   signing block of the published APK and applies it to your unsigned APK. If the result is byte-identical to the
   published file, the builds are identical.

   ```bash
   apksigcopier compare app-release.apk --unsigned app-play-release-unsigned.apk
   ```

2. **If that fails, find the difference.** Unzip both and compare the trees:

   ```bash
   mkdir a b && unzip -q app-release.apk -d a && unzip -q app-play-release-unsigned.apk -d b
   diff -r a b
   ```

   `META-INF/` can differ only in the signature files; everything else, the dex files, `resources.arsc`, the native
   libraries and the assets, must match. Because `minSdk` is 26, the app uses APK signature scheme v2 and later,
   which signs the whole file from outside the zip entries and adds no digests to `META-INF`.
3. Check the published signer: `apksigner verify --print-certs app-release.apk` shows the certificate. It should
   match the certificate of the app on Play.

## What is not reproducible yet

- **No verified rebuild.** The procedure above has not been run by a second party, and no build of a release has
  been compared to another. Treat every statement here as unverified until it is.
- **The Navia AARs are inputs, not outputs.** They are built from the `navia` repository by its own release
  workflow, from Rust and Go sources, and fetched from its GitHub release assets, pinned by SHA-256 in
  `gradle/verification-metadata.xml`. Whether those builds are byte-identical is not established, so a rebuild
  from the app source alone depends on trusting, or separately rebuilding, the AARs.
- **Toolchain versions are not pinned to a patch level.** The Gradle, AGP and Kotlin versions are exact. The JDK is
  "latest Temurin 17", the SDK build-tools are whatever AGP selects, and the CI runner image is not fixed, so two
  builds months apart may use different patch levels. `gradle/verification-metadata.xml` pins every artifact by SHA-256 but does not verify signatures, and there
  is no lock file. Versions come from the catalog.
- **Secrets are inputs.** The Firebase configuration comes from a repository secret and the mediator address from
  build variables. You must recover them from the published APK.
- **Absolute paths and timestamps.** The build sets no explicit source-date or path-prefix mapping. AGP and R8
  normally produce stable output, but this has not been tested here, and a difference there would show up in step 2.
- **Dependency metadata.** AGP includes dependency information in the signing block by default. It is covered by
  step 1, which copies the whole block, but it means the unsigned and signed files differ by more than a signature.
- **The AAB is not covered.** Play re-signs and splits it. Only the APK is compared.
