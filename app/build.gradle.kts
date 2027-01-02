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

// Explicit: inside a Kotlin DSL script `java` resolves to the JavaPluginExtension
// accessor, so fully-qualified java.* references do not compile here.
import java.security.MessageDigest
import javax.inject.Inject

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.hilt.gradle)
    alias(libs.plugins.ksp)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.spotless)
}

// The application module applies the Google Services plugin when it has a google-services.json;
// BuildConfig.FIREBASE_CONFIGURED carries that answer into the play flavour, which shows background delivery as
// unavailable without it. The foss flavour has no Firebase at all.
val firebaseConfigured = rootProject.file("androidApp/google-services.json").exists()

spotless {
    val ktlintVersion = libs.versions.ktlint.get()
    kotlin {
        target("src/**/*.kt")
        targetExclude(
            "**/build/**",
            "**/.kotlin/**",
            "**/generated/**",
        )
        ktlint(ktlintVersion)
            .editorConfigOverride(
                mapOf(
                    "ktlint_standard_no-wildcard-imports" to "enabled",
                    "ktlint_standard_max-line-length" to "disabled",
                    "ktlint_standard_function-naming" to "disabled",
                    "ktlint_standard_property-naming" to "disabled",
                ),
            )
        trimTrailingWhitespace()
        endWithNewline()
    }
    kotlinGradle {
        target("*.gradle.kts")
        ktlint(ktlintVersion)
        trimTrailingWhitespace()
        endWithNewline()
    }
    format("xml") {
        target("src/main/res/**/*.xml")
        targetExclude("**/build/**")
        trimTrailingWhitespace()
        endWithNewline()
    }
}

// Make Kotlin compilation depend on Spotless check is intentionally NOT wired here:
// Spotless violations should not block local builds. Run :app:spotlessApply manually.

// Configure KSP for Room
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

val envVars: Map<String, String> by rootProject.extra
val appVersionName: String by rootProject.extra
val appVersionCode: Int by rootProject.extra
val baseUrlWebsocket: String by rootProject.extra

// The onion addresses of mediator, comma separated, the live one first and the cold spare after it (the server deployment README,
// "Onion path"). Empty is allowed: the build then has no Tor path. A -PMEDIATOR_ONION_HOSTS beats .env. Whitespace around an
// entry is dropped here; verifyOnionHosts refuses the value when an entry is not a version 3 address (OnionHosts.kt has the same rules).
val mediatorOnionHosts =
    (project.findProperty("MEDIATOR_ONION_HOSTS") as String? ?: envVars["MEDIATOR_ONION_HOSTS"] ?: "")
        .split(',')
        .map { it.trim() }
        .joinToString(",")

// The token issuer's plain-network origin, the last route of a payment request. Over Tor it is reached through the mediator's own onion. A -PPAY_ISSUER_URL beats .env.
val payIssuerUrl = project.findProperty("PAY_ISSUER_URL") as String? ?: envVars["PAY_ISSUER_URL"] ?: "https://pay.nyxchat.co"

// Whether Settings offers "Redeem an activation code". On in the Play build (activation codes are sold on the site only, never in a store). A -PPAY_CODE_ENTRY beats .env.
val payCodeEntry = (project.findProperty("PAY_CODE_ENTRY") as String? ?: envVars["PAY_CODE_ENTRY"] ?: "true").toBoolean()
// The Android sources stay in the layout of an Android module: src/main, src/test and src/androidTest.
// src/jvmShared/kotlin is compiled by both targets (docs: desktop plan, "One Gradle module compiled for two targets").
kotlin {
    androidTarget {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }
    jvm("desktop") {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }
    sourceSets {
        androidMain { kotlin.srcDirs("src/main/java", "src/jvmShared/kotlin") }
        androidUnitTest { kotlin.srcDirs("src/test/java", "src/jvmSharedTest/kotlin") }
        androidInstrumentedTest { kotlin.srcDir("src/androidTest/java") }
        named("desktopMain") { kotlin.srcDir("src/jvmShared/kotlin") }
        named("desktopTest") { kotlin.srcDir("src/jvmSharedTest/kotlin") }
    }
    // The flavour source sets are named android + flavour; the unit test ones androidUnitTest + flavour
    val flavourDirs =
        mapOf(
            "androidPlay" to "src/play/java",
            "androidFoss" to "src/foss/java",
            "androidUnitTestPlay" to "src/testPlay/java",
            "androidUnitTestFoss" to "src/testFoss/java",
        )
    sourceSets.matching { it.name in flavourDirs }.configureEach { kotlin.srcDir(flavourDirs.getValue(name)) }
}

android {
    namespace = "com.nyx.nyxchat"
    compileSdk = 36

    defaultConfig {
        minSdk = 26

        testInstrumentationRunner = "com.nyx.nyxchat.HiltTestRunner"
        vectorDrawables {
            useSupportLibrary = true
        }

        buildConfigField("String", "APPLICATION_ID", "\"com.nyx.nyxchat\"")
        buildConfigField("String", "CLIENT_PLATFORM", "\"android\"")
        buildConfigField("String", "VERSION_NAME", "\"$appVersionName\"")
        buildConfigField("int", "VERSION_CODE", appVersionCode.toString())

        // Add BuildConfig fields from .env
        buildConfigField("String", "BASE_URL_WEBSOCKET", "\"$baseUrlWebsocket\"")
        buildConfigField("String", "FIXED_MEDIATOR_DID", "\"${envVars["FIXED_MEDIATOR_DID"] ?: ""}\"")
        buildConfigField("String", "MEDIATOR_ONION_HOSTS", "\"$mediatorOnionHosts\"")
        buildConfigField("String", "PAY_ISSUER_URL", "\"$payIssuerUrl\"")
        buildConfigField("boolean", "PAY_CODE_ENTRY", payCodeEntry.toString())
        buildConfigField("boolean", "FIREBASE_CONFIGURED", firebaseConfigured.toString())
    }

    // play carries the Google code (Firebase push, Play Billing, Play in-app update) in src/play; foss has
    // none of it, and a small stand-in for each interface in src/foss.
    flavorDimensions += "distribution"
    productFlavors {
        create("play") {
            dimension = "distribution"
            isDefault = true
        }
        create("foss") {
            dimension = "distribution"
            buildConfigField("boolean", "FIREBASE_CONFIGURED", "false")
        }
    }

    // One copy of navia's ratchet vectors, read by the unit tests as a resource and by the device test as an asset
    sourceSets {
        getByName("main") {
            manifest.srcFile("src/main/AndroidManifest.xml")
            java.setSrcDirs(listOf("src/main/java"))
            res.setSrcDirs(listOf("src/main/res"))
            assets.setSrcDirs(listOf("src/main/assets"))
        }
        getByName("play") {
            manifest.srcFile("src/play/AndroidManifest.xml")
            java.setSrcDirs(listOf("src/play/java"))
        }
        getByName("foss") {
            java.setSrcDirs(listOf("src/foss/java"))
        }
        getByName("test") {
            java.setSrcDirs(listOf("src/test/java"))
            resources.setSrcDirs(listOf("src/test/resources", "src/fixtures"))
        }
        getByName("testPlay") { java.setSrcDirs(listOf("src/testPlay/java")) }
        getByName("testFoss") { java.setSrcDirs(listOf("src/testFoss/java")) }
        getByName("androidTest") {
            java.setSrcDirs(listOf("src/androidTest/java"))
            assets.setSrcDirs(listOf("src/androidTest/assets", "src/fixtures"))
        }
    }

    // Critical: Enable default return values for Android framework methods in unit tests
    testOptions {
        targetSdk = 36
        unitTests {
            isReturnDefaultValues = true
            isIncludeAndroidResources = true
            // Mockito's inline mock maker attaches its agent to the test JVM at the first mock.
            // After a Robolectric native-graphics test (@GraphicsMode NATIVE) has run in a JVM,
            // that attach fails ("Could not self-attach to current VM") and so does every mock
            // after it, unless the JVM started its attach listener at launch. With it, the result
            // does not depend on the order the test classes run in.
            all {
                it.jvmArgs("-XX:+StartAttachListener")
                // The Robolectric suite outgrew the 512 MiB default worker heap, and then 1 GiB: its sandboxes
                // keep the instrumented android-all jar and the app's classes alive, and the last classes died
                // of OutOfMemoryError while loading that jar.
                it.maxHeapSize = "2g"
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        aidl = false
        buildConfig = true
        renderScript = false
        shaders = false
    }
}

// The onion addresses of the mediator (MEDIATOR_ONION_HOSTS) are baked into BuildConfig and into the network security
// config. They must be version 3 addresses, or Tor refuses to start and the cleartext exception would name a host that
// is not one. The rules are those of OnionHosts.parse (data/tor/OnionHosts.kt): one to eight entries, no repeats,
// each 56 lowercase base32 characters and ".onion", which decode to a key, a two-byte checksum and version 3.
// The checksum is the first two bytes of SHA3-256(".onion checksum" || key || 0x03).
object OnionHostRules {
    private const val MAX_HOSTS = 8
    private const val BASE32 = "abcdefghijklmnopqrstuvwxyz234567"

    /** Why [raw] is not a list of onion hosts, or null when it is one (an empty value is: no Tor path). */
    fun problem(raw: String): String? {
        if (raw.isBlank()) return null
        val entries = raw.split(',').map { it.trim() }
        if (entries.size > MAX_HOSTS) return "more than $MAX_HOSTS entries"
        entries.forEachIndexed { index, entry ->
            if (entry.isEmpty()) return "entry ${index + 1} is empty"
            if (!isV3Address(entry)) {
                return "entry ${index + 1} is not a version 3 onion address " +
                    "(56 lowercase base32 characters and .onion, with a valid checksum)"
            }
        }
        if (entries.toSet().size != entries.size) return "an address is listed twice"
        return null
    }

    private fun isV3Address(entry: String): Boolean {
        if (!entry.endsWith(".onion") || entry.length != 56 + ".onion".length) return false
        val label = entry.substring(0, 56)
        if (label.any { it !in BASE32 }) return false
        val decoded = ByteArray(35)
        var buffer = 0
        var bits = 0
        var index = 0
        for (char in label) {
            buffer = (buffer shl 5) or BASE32.indexOf(char)
            bits += 5
            if (bits >= 8) {
                bits -= 8
                decoded[index++] = ((buffer shr bits) and 0xFF).toByte()
            }
        }
        if (decoded[34].toInt() != 3) return false
        val digest = MessageDigest.getInstance("SHA3-256")
        digest.update(".onion checksum".toByteArray(Charsets.US_ASCII))
        digest.update(decoded.copyOfRange(0, 32))
        digest.update(3.toByte())
        return digest.digest().copyOfRange(0, 2).contentEquals(decoded.copyOfRange(32, 34))
    }
}

abstract class VerifyOnionHosts : DefaultTask() {
    @get:Input
    abstract val onionHosts: Property<String>

    @TaskAction
    fun verify() {
        OnionHostRules.problem(onionHosts.get())?.let {
            throw GradleException(
                "MEDIATOR_ONION_HOSTS is not a list of onion addresses: $it. See OnionHosts.kt and the server deployment README, \"Onion path\".",
            )
        }
    }
}

// Writes res/xml/network_security_config.xml from the template (src/main/netsec): cleartext stays off for the whole app,
// and exactly the onion hosts get a domain-config that allows it, because ws://<onion>/ws and http://<onion>/... are not
// TLS (the onion address authenticates the service, and the Tor circuit encrypts the stream). No host, no domain-config.
abstract class GenerateNetworkSecurityConfig : DefaultTask() {
    @get:Input
    abstract val onionHosts: Property<String>

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val template: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val hosts = onionHosts.get()
        OnionHostRules.problem(hosts)?.let { throw GradleException("MEDIATOR_ONION_HOSTS is not a list of onion addresses: $it") }
        val block =
            if (hosts.isBlank()) {
                "<!-- No onion host in this build: no cleartext exception. -->"
            } else {
                val domains = hosts.split(',').joinToString("\n") { "        <domain includeSubdomains=\"false\">${it.trim()}</domain>" }
                "<domain-config cleartextTrafficPermitted=\"true\">\n$domains\n    </domain-config>"
            }
        val marker = "<!-- @ONION_DOMAIN_CONFIG@ -->"
        val text = template.get().asFile.readText()
        check(text.split(marker).size == 2) { "The template must hold the onion marker exactly once" }
        val out = outputDir.get().file("xml/network_security_config.xml").asFile
        out.parentFile.mkdirs()
        out.writeText(text.replace(marker, block))
    }
}

val verifyOnionHosts =
    tasks.register<VerifyOnionHosts>("verifyOnionHosts") {
        group = "verification"
        description = "Fails when MEDIATOR_ONION_HOSTS holds an entry that is not a version 3 onion address."
        onionHosts.set(mediatorOnionHosts)
    }

// Every variant gets the network security config, so a bad list stops every build, not only the release one.
tasks.matching { it.name == "preBuild" }.configureEach {
    dependsOn(verifyOnionHosts)
}

// A frame that ends in the magic bytes the media server puts in at the join of a group call is not decrypted. libwebrtc takes
// such a frame only when it is one of LiveKit's fixed blank frames, which a version bump must not lose
// (docs/protocols/group-calls.md, "Keys").
abstract class VerifyWebRtcFrameGuard : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val aar: ConfigurableFileCollection

    @get:Inject
    abstract val archives: ArchiveOperations

    @TaskAction
    fun verify() {
        val libraries = aar.files.flatMap { archives.zipTree(it).matching { include("jni/*/liblkjingle_peerconnection_so.so") }.files }
        check(libraries.isNotEmpty()) { "No libwebrtc to check" }
        val guard = "dropping frame with SIF trailer but unexpected payload"
        val without = libraries.filterNot { guard in String(it.readBytes(), Charsets.ISO_8859_1) }.map { it.parentFile.name }
        check(without.isEmpty()) { "libwebrtc without the guard on server frames: $without" }
    }
}

val verifyWebRtcFrameGuard =
    tasks.register<VerifyWebRtcFrameGuard>("verifyWebRtcFrameGuard") {
        group = "verification"
        description = "Fails when the shipped libwebrtc would play any frame that ends in the media server's magic bytes."
    }

tasks.named("check") { dependsOn(verifyWebRtcFrameGuard) }

// The AAR the app really gets, whichever dependency asked for that version
androidComponents {
    onVariants { variant ->
        verifyWebRtcFrameGuard.configure {
            aar.from(
                variant.runtimeConfiguration.incoming
                    .artifactView {
                        attributes.attribute(Attribute.of("artifactType", String::class.java), "aar")
                        componentFilter { it is ModuleComponentIdentifier && it.module == "android-prefixed" }
                    }.files,
            )
        }
    }
}

// Android matches a request for sr-Latn to values-b+sr+Latn only, as values-sr counts as Cyrillic there. The strings are
// written once, in values-sr, and copied under the Latin tag.
@CacheableTask
abstract class GenerateSerbianLatinStrings : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sourceDir: DirectoryProperty

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @get:Inject
    abstract val files: FileSystemOperations

    @TaskAction
    fun generate() {
        files.sync {
            from(sourceDir)
            into(outputDir.dir("values-b+sr+Latn"))
        }
    }
}

// The desktop target has no aapt: R is generated from the same res/ tree, with ids that only have to be stable within one
// build, and the resource files travel in the jar for the compat layer to read (src/desktopMain, com.nyx.nyxchat.resources).
abstract class GenerateDesktopResourceIds : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val resDir: DirectoryProperty

    @get:OutputDirectory
    abstract val kotlinDir: DirectoryProperty

    @get:OutputDirectory
    abstract val resourcesDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val res = resDir.get().asFile

        fun valueNames(tag: String): List<String> {
            val pattern = Regex("""<$tag\s+name="([^"]+)"""")
            return res
                .listFiles { f -> f.isDirectory && f.name.startsWith("values") }!!
                .flatMap { dir -> dir.listFiles { f -> f.extension == "xml" }!!.toList() }
                .flatMap { file -> pattern.findAll(file.readText()).map { it.groupValues[1] }.toList() }
        }

        fun fileNames(prefix: String): List<String> =
            res
                .listFiles { f -> f.isDirectory && (f.name == prefix || f.name.startsWith("$prefix-")) }!!
                .flatMap { dir -> dir.listFiles()!!.map { it.nameWithoutExtension } }

        val types =
            linkedMapOf(
                "string" to valueNames("string"),
                "plurals" to valueNames("plurals"),
                "drawable" to fileNames("drawable"),
                "font" to fileNames("font"),
                "raw" to fileNames("raw"),
            ).mapValues { (_, names) -> names.distinct().sorted() }

        val source = StringBuilder("package com.nyx.nyxchat\n\nobject R {\n")
        val resources =
            resourcesDir.get().asFile.resolve("res/ids").apply {
                deleteRecursively()
                mkdirs()
            }
        types.entries.forEachIndexed { typeIndex, (type, names) ->
            source.append("    object $type {\n")
            names.forEachIndexed { index, name ->
                source.append("        const val ${name.replace('.', '_')} = ${0x7f000000 or ((typeIndex + 1) shl 16) or index}\n")
            }
            source.append("    }\n")
            resources.resolve("$type.txt").writeText(names.joinToString("\n", postfix = "\n"))
        }
        val valueFiles =
            res
                .listFiles { f -> f.isDirectory && f.name.startsWith("values") }!!
                .sortedBy { it.name }
                .flatMap { dir ->
                    dir
                        .listFiles { f ->
                            f.name.startsWith("strings") || f.name == "plurals.xml"
                        }!!
                        .sortedBy { it.name }
                        .map { "${dir.name}/${it.name}" }
                }
        resources.resolve("value-files.txt").writeText(valueFiles.joinToString("\n", postfix = "\n"))
        source.append("}\n")
        kotlinDir
            .get()
            .file("com/nyx/nyxchat/R.kt")
            .asFile
            .apply { parentFile.mkdirs() }
            .writeText(source.toString())
    }
}

abstract class GenerateDesktopBuildConfig : DefaultTask() {
    @get:Input
    abstract val fields: MapProperty<String, String>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun generate() {
        val body = fields.get().entries.joinToString("\n") { (declaration, value) -> "    const val $declaration = $value" }
        outputDir
            .get()
            .file("com/nyx/nyxchat/BuildConfig.kt")
            .asFile
            .apply { parentFile.mkdirs() }
            .writeText("package com.nyx.nyxchat\n\nobject BuildConfig {\n$body\n}\n")
    }
}

val generateDesktopResourceIds =
    tasks.register<GenerateDesktopResourceIds>("generateDesktopResourceIds") {
        resDir.set(layout.projectDirectory.dir("src/main/res"))
        kotlinDir.set(layout.buildDirectory.dir("generated/desktop/ids/kotlin"))
        resourcesDir.set(layout.buildDirectory.dir("generated/desktop/ids/resources"))
    }

val generateDesktopBuildConfig =
    tasks.register<GenerateDesktopBuildConfig>("generateDesktopBuildConfig") {
        fun quoted(value: String) = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        fields.put("DEBUG: Boolean", (project.findProperty("DESKTOP_DEBUG") as String? ?: "false"))
        fields.put("APPLICATION_ID: String", quoted("com.nyx.nyxchat"))
        fields.put("CLIENT_PLATFORM: String", quoted("desktop"))
        fields.put("VERSION_NAME: String", quoted(appVersionName))
        fields.put("VERSION_CODE: Int", appVersionCode.toString())
        fields.put("BASE_URL_WEBSOCKET: String", quoted(baseUrlWebsocket))
        fields.put("FIXED_MEDIATOR_DID: String", quoted(envVars["FIXED_MEDIATOR_DID"] ?: ""))
        fields.put("MEDIATOR_ONION_HOSTS: String", quoted(mediatorOnionHosts))
        fields.put("PAY_ISSUER_URL: String", quoted(payIssuerUrl))
        fields.put("PAY_CODE_ENTRY: Boolean", payCodeEntry.toString())
        fields.put("FIREBASE_CONFIGURED: Boolean", "false")
        outputDir.set(layout.buildDirectory.dir("generated/desktop/buildconfig/kotlin"))
    }

kotlin.sourceSets.named("desktopMain") {
    kotlin.srcDir(generateDesktopResourceIds.flatMap { it.kotlinDir })
    kotlin.srcDir(generateDesktopBuildConfig.flatMap { it.outputDir })
    resources.srcDir(generateDesktopResourceIds.flatMap { it.resourcesDir })
}

tasks.named<Copy>("desktopProcessResources") {
    from("src/main/res") {
        include("values*/strings*.xml", "values*/plurals.xml", "drawable*/**", "font/**", "raw/**")
        into("res")
    }
    from("src/main/assets") {
        include("emoji.json", "THIRD_PARTY_NOTICES.md")
        into("assets")
    }
    dependsOn(syncNotices)
}

// DomainLayerImportsTest reads the domain/ sources as text at runtime. Declaring them as an input
// keeps a cached test result from hiding a new layer leak that leaves the bytecode unchanged.
tasks.withType<Test>().configureEach {
    inputs
        .dir("src/main/java/com/nyx/nyxchat/domain")
        .withPathSensitivity(PathSensitivity.RELATIVE)
        .withPropertyName("domainSourcesForImportRatchet")
    inputs
        .dir("src/jvmShared/kotlin/com/nyx/nyxchat/domain")
        .withPathSensitivity(PathSensitivity.RELATIVE)
        .withPropertyName("sharedDomainSourcesForImportRatchet")
}

tasks.withType<Test>().configureEach {
    testLogging.exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
}

// CallMediaBuildTest reads the keep rules, this script and the catalog as text, CrashSlotTest the keep
// rules. Declaring them as inputs keeps a cached test result from hiding a change to a keep rule, the
// ABI filter or the WebRTC pin.
tasks.withType<Test>().configureEach {
    inputs
        .files("../androidApp/proguard-rules.pro", "../androidApp/build.gradle.kts", "build.gradle.kts", "../gradle/libs.versions.toml")
        .withPathSensitivity(PathSensitivity.RELATIVE)
        .withPropertyName("buildFilesForCallMediaRatchet")
}

// MergedManifestTest checks the manifest each variant ships, which the application module merges. The
// manifest Robolectric loads for unit tests is a separate merge that leaves out src/main/AndroidManifest.xml
// (its tools:node removals and its meta-data), so each variant's unit test task gets the application's
// merged manifest as an input and its path as the nyx.mergedManifest system property.
androidComponents {
    onVariants { variant ->
        val networkSecurityConfig =
            tasks.register<GenerateNetworkSecurityConfig>(
                "generate${variant.name.replaceFirstChar(Char::uppercaseChar)}NetworkSecurityConfig",
            ) {
                onionHosts.set(mediatorOnionHosts)
                template.set(file("src/main/netsec/network_security_config.template.xml"))
            }
        variant.sources.res?.addGeneratedSourceDirectory(networkSecurityConfig, GenerateNetworkSecurityConfig::outputDir)

        val serbianLatin =
            tasks.register<GenerateSerbianLatinStrings>(
                "generate${variant.name.replaceFirstChar(Char::uppercaseChar)}SerbianLatinStrings",
            ) {
                sourceDir.set(layout.projectDirectory.dir("src/main/res/values-sr"))
            }
        variant.sources.res?.addGeneratedSourceDirectory(serbianLatin, GenerateSerbianLatinStrings::outputDir)

        val variantName = variant.name.replaceFirstChar(Char::uppercaseChar)
        val mergedManifest =
            rootProject.layout.projectDirectory.file(
                "androidApp/build/merged-manifest/${variant.name}/AndroidManifest.xml",
            )
        val unitTestTaskName = "test${variantName}UnitTest"
        val flavorName = variant.flavorName
        tasks.withType<Test>().configureEach {
            if (name == unitTestTaskName) {
                dependsOn(":androidApp:export${variantName}MergedManifest")
                inputs
                    .file(mergedManifest)
                    .withPathSensitivity(PathSensitivity.NONE)
                    .withPropertyName("mergedManifest")
                jvmArgumentProviders.add(
                    CommandLineArgumentProvider {
                        listOf(
                            "-Dnyx.mergedManifest=${mergedManifest.asFile.absolutePath}",
                            "-Dnyx.flavor=$flavorName",
                        )
                    },
                )
            }
        }
    }
}

// The one copy of the notices lives at the repo root; the Licences screen reads the build-time copy from assets
val syncNotices by tasks.registering(Copy::class) {
    from(rootProject.file("THIRD_PARTY_NOTICES.md"))
    into("src/main/assets")
}

// The foss APK's copy replaces the one above and leaves out the "Play build only" part, up to the next "## " heading
val syncFossNotices by tasks.registering {
    val notices = rootProject.file("THIRD_PARTY_NOTICES.md")
    val fossNotices = file("src/foss/assets/THIRD_PARTY_NOTICES.md")
    inputs.file(notices)
    outputs.file(fossNotices)
    doLast {
        fossNotices.parentFile.mkdirs()
        fossNotices.writeText(notices.readText().replace(Regex("(?s)### Play build only\n.*?(?=\n## )\n"), ""))
    }
}
tasks.named("preBuild") { dependsOn(syncNotices, syncFossNotices) }

dependencies {
    // The desktop target; its libraries are not in the Android app, so they have no row in the Android notices (THIRD_PARTY_NOTICES.md).
    add("desktopMainImplementation", libs.cmp.runtime)
    add("desktopMainImplementation", libs.cmp.foundation)
    add("desktopMainImplementation", libs.cmp.material3)
    add("desktopMainImplementation", libs.cmp.ui)
    add("desktopMainImplementation", libs.cmp.ui.tooling.preview)
    add("desktopMainImplementation", libs.jb.lifecycle.viewmodel.compose)
    add("desktopMainImplementation", libs.jb.lifecycle.runtime.compose)
    add("desktopMainImplementation", libs.jb.navigation.compose)
    add("desktopMainImplementation", libs.haze)
    add("desktopMainImplementation", libs.androidx.graphics.shapes.desktop)
    add("desktopMainImplementation", libs.kotlinx.coroutines.swing)
    add("desktopMainImplementation", libs.tink)
    add("desktopMainImplementation", libs.android.json)
    add("desktopMainImplementation", libs.zxing.core)
    add("desktopMainImplementation", libs.gson)
    add("desktopTestImplementation", libs.junit)
    add("desktopTestImplementation", libs.kotlinx.coroutines.test)
    add("desktopTestImplementation", libs.mockito.core)
    add("desktopTestImplementation", libs.mockito.kotlin)
    add("desktopTestImplementation", compose.desktop.uiTestJUnit4)
    // Skia's native library, for the tests that run the decode child
    add("desktopTestRuntimeOnly", compose.desktop.currentOs)
    add("desktopMainApi", libs.dagger)
    // The UniFFI classes of navia_core, navia_tor and navia_call; the libraries are the natives bundled by :desktopApp
    add("desktopMainApi", variantOf(libs.navia.desktop) { artifactType("jar") })
    add("desktopMainApi", variantOf(libs.navia.call) { artifactType("jar") })
    add("desktopMainApi", libs.jna)
    add("desktopMainApi", libs.okhttp)
    add("desktopMainImplementation", libs.okhttp.logging)
    add("desktopMainApi", libs.androidx.sqlite)
    add("desktopMainApi", libs.androidx.room.runtime)
    add("kspDesktop", libs.androidx.room.compiler)

    // Guava arrives through media3-common at 33.3.1-android, which has GHSA-xxph-c9ww-hj94 (unbounded
    // allocation when Guava collections are Java-deserialized). Raise it to the patched release.
    constraints {
        implementation("com.google.guava:guava:33.7.2-android") {
            because("GHSA-xxph-c9ww-hj94 in the 33.3.1-android that media3-common pulls in")
        }
    }

    // Google, in the play flavour only: the foss flavour carries none of it (src/foss has the stand-ins).
    // Firebase BoM, with Cloud Messaging only (versions managed by the BoM). Firebase Analytics stays out of
    // the app; MergedManifestTest fails if its components or ad permissions reach the manifest.
    "playImplementation"(platform("com.google.firebase:firebase-bom:34.1.0"))
    "playImplementation"("com.google.firebase:firebase-messaging")
    // Task.await() for the FCM token calls (data/push/FirebasePushTokenClient)
    "playImplementation"(libs.kotlinx.coroutines.play.services)
    // GoogleApiAvailability: background delivery needs Google Play services
    // (data/push/GooglePlayServicesProbe)
    "playImplementation"(libs.play.services.base)
    // Play's IMMEDIATE in-app update, started when the mediator refuses this build
    // (data/repository/InAppUpdateRepositoryImpl)
    "playImplementation"(libs.play.app.update.ktx)
    // The subscription purchase and its restore (data/pay/play/PlayBilling); Play verifies it, the issuer asks Play
    "playImplementation"(libs.play.billing.ktx)

    val composeBom = platform(libs.androidx.compose.bom)
    implementation(composeBom)
    androidTestImplementation(composeBom)

    // Navia DIDComm library
    // WebRTC for calls (data/call/webrtc). Its native code finds Java classes by name through JNI,
    // so proguard-rules.pro keeps livekit.org.webrtc.
    implementation(libs.webrtc.android)
    // Group calls: the LiveKit room client on the same libwebrtc (data/gcall).
    // Its own JNA would sit beside the Navia one; the @aar below is the one that ships
    implementation(libs.livekit.android) {
        exclude(group = "net.java.dev.jna", module = "jna")
    }
    // A track's encryption type is a protobuf enum; LiveKit brings the runtime itself
    compileOnly(libs.protobuf.javalite)
    testCompileOnly(libs.protobuf.javalite)
    implementation(libs.androidx.core.telecom)

    // The release assets carry no POM, so each AAR is requested as an explicit artifact.
    implementation(variantOf(libs.navia) { artifactType("aar") })
    implementation("net.java.dev.jna:jna:5.19.1@aar")
    // Snowflake and webtunnel bridge clients (gomobile, no GPL code), run in-process for navia-tor
    // (data/tor/BridgeTransports). Same version as navia, a separate AAR.
    implementation(variantOf(libs.navia.pt) { artifactType("aar") })

    // Core Android dependencies
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.splashscreen)
    implementation(libs.material)

    // Haze - Backdrop blur effects
    implementation("dev.chrisbanes.haze:haze:1.7.2")

    // The desktop component is Dagger; its factories for the @Inject classes of this module are generated here
    add("kspDesktop", libs.dagger.compiler)

    // Hilt Dependency Injection
    implementation(libs.hilt.android)
    add("kspAndroid", libs.hilt.android.compiler)
    // WorkManager, with Hilt-injected workers; api, since the Application in androidApp is its Configuration.Provider (docs/protocols/attachments.md, "On the device")
    api(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.hilt.work)
    add("kspAndroid", libs.androidx.hilt.compiler)
    // Media3 playback over the encrypted blob store (docs/protocols/attachments.md, "On the device"); no media3-session
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.datasource)
    // Orientation of a picked photo on API 26-27, before it is re-encoded without metadata (docs/protocols/attachments.md, "On the device")
    implementation(libs.androidx.exifinterface)
    // Voice notes and video (docs/protocols/attachments.md, "On the device"): the MP4 muxer with explicit zero
    // timestamps, the transcoder, and in-app video capture; no media3-session
    implementation(libs.androidx.media3.transformer)
    implementation(libs.androidx.media3.muxer)
    implementation(libs.androidx.camera.video)
    // Hilt and instrumented tests.
    androidTestImplementation(libs.hilt.android.testing)
    kspAndroidTest(libs.hilt.android.compiler)
    kspAndroidTest(libs.androidx.hilt.compiler)
    kspAndroidTest(libs.androidx.room.compiler)
    // Hilt and Robolectric tests.
    testImplementation(libs.hilt.android.testing)
    kspTest(libs.hilt.android.compiler)
    kspTest(libs.androidx.hilt.compiler)
    kspTest(libs.androidx.room.compiler)

    // Arch Components
    implementation(libs.androidx.lifecycle.runtime.compose)
    // ProcessLifecycleOwner - drives the background app lock (ui/security/AppLockObserver)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.hilt.navigation.compose)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    add("kspAndroid", libs.androidx.room.compiler)

    // SQLCipher for database encryption
    implementation(libs.sqlcipher)
    implementation(libs.androidx.sqlite.ktx)

    // Compose
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    // Shapes and morphs for the PIN indicator
    implementation(libs.androidx.graphics.shapes)

    // Biometrics
    implementation(libs.androidx.biometric.ktx)

    // Coil for image loading; api, since the Application in androidApp is its SingletonImageLoader.Factory
    api(libs.coil.compose)

    // Security for encrypted preferences
    implementation(libs.androidx.security.crypto)

    // Network security
    implementation(libs.okhttp)
    implementation(libs.okhttp.logging)

    // JSON serialization
    implementation(libs.gson)

    // Ed25519 verification for the signed organisation directory. java.security's "Ed25519" is
    // API 33+ and minSdk here is 26, so the verification runs through Tink's pure-Java
    // implementation instead (com.google.crypto.tink.subtle.Ed25519Verify).
    implementation(libs.tink.android)

    // UnifiedPush connector: the PushService entry point and the distributor calls behind
    // data/push (NyxUnifiedPushService, UnifiedPushGateway). It declares com.google.crypto.tink:tink
    // at runtime, which carries the same classes as the tink-android above, so it is excluded and
    // the connector runs on the pinned tink-android.
    implementation(libs.unifiedpush.connector) {
        exclude(group = "com.google.crypto.tink", module = "tink")
    }

    // Camera and QR code scanning
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    // QR code generation
    implementation(libs.zxing.core)
    implementation(libs.zxing.cpp.android)

    // Tooling
    debugImplementation(libs.androidx.compose.ui.tooling)
    // Instrumented tests
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    // Local tests: jUnit, coroutines, Android runner
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)

    // Mockito for mocking
    testImplementation(libs.mockito.core)
    testImplementation(libs.mockito.kotlin)

    // Robolectric for Android framework testing
    testImplementation(libs.robolectric)

    // MockWebServer for the signed-directory HTTP client
    testImplementation(libs.okhttp.mockwebserver)

    // Instrumented tests: jUnit rules and runners

    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
}
