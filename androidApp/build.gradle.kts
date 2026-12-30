/*
 * Copyright (C) 2022 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * Modifications Copyright (C) 2025-2026 Nyx Chat D.O.O., under the GNU AGPL version 3
 */

import com.android.build.api.artifact.SingleArtifact
import org.gradle.api.artifacts.component.ComponentIdentifier
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.artifacts.result.ResolvedDependencyResult
import java.io.File
import java.net.URI
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.hilt.gradle)
    alias(libs.plugins.ksp)
    alias(libs.plugins.dependency.check)
    alias(libs.plugins.spotless)
}

// google-services.json is gitignored (it carries Firebase API keys), so apply the
// Google Services plugin only when the file is present. CI and fresh checkouts can
// then compile, lint and test without it; release builds get the file from the
// GOOGLE_SERVICES_JSON secret via .github/actions/setup-android-build. BuildConfig.FIREBASE_CONFIGURED
// of the app library carries the same answer into the app, which shows background delivery as unavailable without it.
// The foss flavour does not read the file: its process...GoogleServices tasks are switched off below.
if (file("google-services.json").exists()) {
    apply(plugin = "com.google.gms.google-services")
    tasks.matching { it.name.startsWith("processFoss") && it.name.endsWith("GoogleServices") }.configureEach { enabled = false }
} else {
    logger.warn("androidApp/google-services.json not found - Firebase services are not configured for this build.")
}

spotless {
    kotlin {
        target("src/**/*.kt")
        ktlint(libs.versions.ktlint.get())
        trimTrailingWhitespace()
        endWithNewline()
    }
    kotlinGradle {
        target("*.gradle.kts")
        ktlint(libs.versions.ktlint.get())
        trimTrailingWhitespace()
        endWithNewline()
    }
}

val appVersionName: String by rootProject.extra
val appVersionCode: Int by rootProject.extra
val baseUrlWebsocket: String by rootProject.extra

// ---------------------------------------------------------------------------
// Release signing
//
// Each of the four values resolves in this order:
//   1. keystore.properties at the repository root (gitignored, local machines)
//   2. RELEASE_* environment variables (what CI exports, see
//      .github/actions/setup-android-build)
//
// A relative storeFile is resolved against the repository root. The release
// build type is signed only when the resolved keystore is really on disk and
// all three credentials are present; otherwise the build stays unsigned and
// says so, so a fresh clone without a key can still run assembleRelease.
// Setup instructions live in DEVELOPMENT.md > Release Process.
// ---------------------------------------------------------------------------
val keystoreProperties =
    Properties().apply {
        val keystorePropertiesFile = rootProject.file("keystore.properties")
        if (keystorePropertiesFile.exists()) {
            keystorePropertiesFile.inputStream().use { load(it) }
        }
    }

fun signingSetting(
    propertyName: String,
    environmentName: String,
): String? =
    keystoreProperties.getProperty(propertyName)?.takeIf { it.isNotBlank() }
        ?: System.getenv(environmentName)?.takeIf { it.isNotBlank() }

val releaseStoreFile =
    signingSetting("storeFile", "RELEASE_KEYSTORE_PATH")?.let { path ->
        File(path).takeIf { it.isAbsolute } ?: rootProject.file(path)
    }
val releaseStorePath = releaseStoreFile?.absolutePath
val releaseStorePassword = signingSetting("storePassword", "RELEASE_KEYSTORE_PASSWORD")
val releaseKeyAlias = signingSetting("keyAlias", "RELEASE_KEY_ALIAS")
val releaseKeyPassword = signingSetting("keyPassword", "RELEASE_KEY_PASSWORD")

val releaseSigningReady =
    releaseStoreFile?.isFile == true &&
        releaseStorePassword != null &&
        releaseKeyAlias != null &&
        releaseKeyPassword != null

when {
    releaseSigningReady ->
        logger.lifecycle("Release signing: using keystore $releaseStorePath - release builds will be SIGNED.")

    releaseStorePath == null ->
        logger.warn(
            "Release signing: no keystore configured (keystore.properties or RELEASE_KEYSTORE_PATH). " +
                "assembleRelease/bundleRelease produce UNSIGNED artifacts. See DEVELOPMENT.md > Release Process.",
        )

    releaseStoreFile?.isFile != true ->
        logger.warn(
            "Release signing: keystore '$releaseStorePath' does not exist. " +
                "assembleRelease/bundleRelease produce UNSIGNED artifacts.",
        )

    else ->
        logger.warn(
            "Release signing: keystore '$releaseStorePath' exists but storePassword/keyAlias/keyPassword are " +
                "incomplete. assembleRelease/bundleRelease produce UNSIGNED artifacts.",
        )
}

// The artifacts are named app-<flavour>-<build type>.apk, app-play-release.aab and so on.
base.archivesName.set("app")

android {
    namespace = "com.nyx.nyxchat.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.nyx.nyxchat"
        minSdk = 26
        targetSdk = 36 // Android 16

        versionCode = appVersionCode
        versionName = appVersionName

        // The two ABIs Navia ships, and the only ones whose WebRTC libraries are 16 KB aligned.
        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

    // The same dimension and names as the app library, whose variants this application picks one by one.
    // Both flavours keep the application id: an F-Droid repository signs with our key, as Play does.
    flavorDimensions += "distribution"
    productFlavors {
        create("play") {
            dimension = "distribution"
            isDefault = true
        }
        create("foss") {
            dimension = "distribution"
        }
    }

    signingConfigs {
        if (releaseSigningReady) {
            create("release") {
                storeFile = releaseStoreFile
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        getByName("debug") {
            // Enable pseudo-localization for testing
            isPseudoLocalesEnabled = true
        }
        getByName("release") {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Absent when no key is configured: the release build then stays unsigned.
            signingConfigs.findByName("release")?.let { signingConfig = it }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    // Play leaves out the languages the phone is not set to. One picked in the app would come later, and show only after a restart
    bundle {
        language {
            enableSplit = false
        }
    }

    // Auto-generate locale config for Android 13+ per-app language support (AGP 8.1.0+)
    androidResources {
        generateLocaleConfig = true // AGP auto-generates LocaleConfig from resources
        // Match exactly with your actual locale directories
        localeFilters.addAll(listOf("en", "sr", "ru", "es", "fr", "de", "it", "pt", "zh", "ja", "ko", "ar", "fa"))
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        jniLibs {
            // Ensure 16KB alignment for Android 16
            useLegacyPackaging = false
            // Keep uncompressed native libraries for 16KB alignment
            keepDebugSymbols += "**/*.so"
        }
        dex {
            useLegacyPackaging = false
        }
    }
}

// At run time the mediator socket fails closed (MediatorDialPolicy): it is dialled only over wss, at a host a
// CertificatePinningConfig names. A release built with another BASE_URL_WEBSOCKET would install, then never
// connect, and a debug build is free to dial a local mediator. This check refuses to build the release instead.
// The host is the `domain = "..."` of MEDIATOR_CONFIG in CertificatePinningConfig.kt, which a release pins in full
// and without a date filter, so a host the pin config does not name has no pin to hold it.
abstract class VerifyReleaseMediatorUrl : DefaultTask() {
    @get:Input
    abstract val websocketUrl: Property<String>

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val pinningConfig: RegularFileProperty

    @TaskAction
    fun verify() {
        val pinnedHosts =
            Regex("""MEDIATOR_CONFIG\s*=\s*CertificatePinningConfig\(\s*domain\s*=\s*"([^"]+)"""")
                .findAll(pinningConfig.get().asFile.readText())
                .map {
                    it.groupValues[1].lowercase()
                }.toSet()
        val url = websocketUrl.get()
        val uri = runCatching { URI(url) }.getOrNull()
        val host = uri?.host?.lowercase()
        val problem =
            when {
                url.isBlank() -> "BASE_URL_WEBSOCKET is not set"
                uri == null || host == null -> "BASE_URL_WEBSOCKET is not a URL with a host"
                uri.scheme != "wss" -> "BASE_URL_WEBSOCKET is not a wss URL"
                host !in pinnedHosts ->
                    "BASE_URL_WEBSOCKET names $host, which no pin names (pinned: ${pinnedHosts.sorted().joinToString()})"
                else -> null
            }
        if (problem != null) {
            throw GradleException("A release build would never connect to its mediator: $problem. See MediatorDialPolicy.")
        }
    }
}

// With flavours the tasks people run are the flavour-named ones, so each name has its three forms.
val releaseArtifactTasks =
    setOf(
        "assembleRelease",
        "bundleRelease",
        "packageRelease",
        "packageReleaseBundle",
        "signReleaseBundle",
        "assemblePlayRelease",
        "bundlePlayRelease",
        "packagePlayRelease",
        "packagePlayReleaseBundle",
        "signPlayReleaseBundle",
        "assembleFossRelease",
        "bundleFossRelease",
        "packageFossRelease",
        "packageFossReleaseBundle",
        "signFossReleaseBundle",
    )

val verifyReleaseMediatorUrl =
    tasks.register<VerifyReleaseMediatorUrl>("verifyReleaseMediatorUrl") {
        group = "verification"
        description = "Fails when BASE_URL_WEBSOCKET is not a wss URL at the host of MEDIATOR_CONFIG."
        websocketUrl.set(baseUrlWebsocket)
        pinningConfig.set(rootProject.file("app/src/jvmShared/kotlin/com/nyx/nyxchat/data/network/security/CertificatePinningConfig.kt"))
    }

// Debug builds are left out: they may dial a local mediator. The check hangs on every task that produces or
// signs the release artifact, not only on the assemble and bundle anchors, so building the package or the bundle
// directly cannot skip it.
tasks.matching { it.name in releaseArtifactTasks }.configureEach {
    dependsOn(verifyReleaseMediatorUrl)
}

// The foss flavour is the build for people who do not want Google in it: its runtime classpath may not hold any of these
// libraries, whoever pulls them in.
abstract class VerifyNoGoogleLibraries : DefaultTask() {
    @get:Input
    abstract val runtimeRoot: Property<ResolvedComponentResult>

    @TaskAction
    fun verify() {
        val seen = mutableSetOf<ComponentIdentifier>()
        val found = sortedSetOf<String>()
        val pending = ArrayDeque(listOf(runtimeRoot.get()))
        while (pending.isNotEmpty()) {
            val component = pending.removeFirst()
            if (!seen.add(component.id)) continue
            (component.id as? ModuleComponentIdentifier)
                ?.takeIf { id -> GOOGLE_GROUPS.any { id.group == it || id.group.startsWith("$it.") } }
                ?.let { found += "${it.group}:${it.module}" }
            component.dependencies.filterIsInstance<ResolvedDependencyResult>().mapTo(pending) { it.selected }
        }
        if (found.isNotEmpty()) {
            throw GradleException("The foss build must carry no Google library, but its runtime classpath holds: ${found.joinToString()}")
        }
    }

    private companion object {
        val GOOGLE_GROUPS =
            listOf(
                "com.google.firebase",
                "com.google.android.gms",
                "com.google.android.play",
                "com.google.android.datatransport",
                "com.google.android.odml",
                "com.google.mlkit",
                "com.android.billingclient",
                "com.android.installreferrer",
            )
    }
}

// The tests are the app library's. The merged manifest of each variant is exported at a fixed path for them (MergedManifestTest).
androidComponents {
    beforeVariants { variant ->
        variant.enableUnitTest = false
        variant.androidTest.enable = false
    }
    onVariants { variant ->
        tasks.register<Copy>("export${variant.name.replaceFirstChar(Char::uppercaseChar)}MergedManifest") {
            from(variant.artifacts.get(SingleArtifact.MERGED_MANIFEST))
            into(layout.buildDirectory.dir("merged-manifest/${variant.name}"))
        }
    }
    onVariants(selector().withFlavor("distribution" to "foss")) { variant ->
        val variantName = variant.name.replaceFirstChar(Char::uppercaseChar)
        val verify =
            tasks.register<VerifyNoGoogleLibraries>("verify${variantName}NoGoogleLibraries") {
                group = "verification"
                description = "Fails when the runtime classpath of $variantName holds a Google library."
                runtimeRoot.set(variant.runtimeConfiguration.incoming.resolutionResult.rootComponent)
            }
        tasks.matching { it.name == "pre${variantName}Build" }.configureEach { dependsOn(verify) }
    }
}

dependencies {
    implementation(project(":app"))
    implementation(libs.hilt.android)
    ksp(libs.hilt.android.compiler)
}

dependencyCheck {
    // Resolved against this module so the path holds from any Gradle invocation
    // directory - the bare relative string was read against the process working
    // directory and the file was never found.
    suppressionFile = file("dependency-check-suppressions.xml").absolutePath
    formats = listOf("HTML")

    // Configure for Android projects - only scan runtime dependencies
    scanConfigurations = listOf("playDebugRuntimeClasspath", "playReleaseRuntimeClasspath")

    // Skip test dependencies to focus on production vulnerabilities
    skipTestGroups = true

    // Auto-update CVE database (checks for updates on each run)
    autoUpdate = true

    // NVD API configuration for faster updates
    nvd {
        apiKey = System.getenv("NVD_API_KEY") ?: ""
        delay = 4000 // 4 second delay between requests (required by NVD)
    }

    // Basic analyzer settings (keep minimal to avoid compatibility issues)
    analyzers {
        assemblyEnabled = false // .NET not needed
        nuspecEnabled = false // .NET not needed
        jarEnabled = true // Essential for Java/Android
        archiveEnabled = true // Essential for dependencies
        // Gradle already knows every dependency's exact coordinates, so the
        // Central search lookup adds nothing here - and search.maven.org
        // times out from CI often enough to fail the whole scan.
        centralEnabled = false
        // OSS Index now requires Sonatype credentials; disabled deliberately
        // instead of self-disabling with a warning on every run.
        ossIndex { enabled = false }
        // cisa.gov answers 403 to CI hosts; CISA publishes the same feed on GitHub.
        kev { url = "https://raw.githubusercontent.com/cisagov/kev-data/develop/known_exploited_vulnerabilities.json" }
    }
}
