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

pluginManagement {
    repositories {
        gradlePluginPortal()
        google()
        mavenCentral()
    }
}

// Navia comes from the release assets of github.com/nyxchat-co/navia: an Ivy repository with no
// metadata, so the AARs are requested as explicit artifacts (app/build.gradle.kts) and pinned by
// gradle/verification-metadata.xml. `-PnaviaRepo=<dir>` swaps in a Maven directory, for a locally
// built navia (see DEVELOPMENT.md).
val naviaVersion =
    Regex("""(?m)^navia\s*=\s*"([^"]+)"""")
        .find(File(rootDir, "gradle/libs.versions.toml").readText())
        ?.groupValues
        ?.get(1)
        ?: error("gradle/libs.versions.toml has no navia version line")
val hostSystem =
    System.getProperty("os.name").let { os ->
        val arch = System.getProperty("os.arch").let { if (it == "aarch64" || it == "arm64") "arm64" else "x64" }
        (
            if (os.startsWith("Mac")) {
                "macos"
            } else if (os.startsWith("Windows")) {
                "windows"
            } else {
                "linux"
            }
        ) + "-" + arch
    }
val naviaRepo: String? = providers.gradleProperty("naviaRepo").orNull

extra["naviaVersion"] = naviaVersion
extra["hostSystem"] = hostSystem
val naviaPrivateScript = File(rootDir, "gradle/navia-private.settings.gradle.kts")
if (naviaPrivateScript.isFile) apply(from = naviaPrivateScript)
val naviaPrivateRepoDir: File? = extra.properties["naviaPrivateRepoDir"] as File?

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // LiveKit's audio-routing fork is published only on JitPack.
        exclusiveContent {
            forRepository { maven { url = uri("https://jitpack.io") } }
            filter { includeGroup("com.github.davidliu") }
        }
        exclusiveContent {
            forRepository {
                if (naviaRepo != null) {
                    maven { url = uri(naviaRepo) }
                } else {
                    ivy {
                        name = "NaviaReleases"
                        url =
                            if (naviaPrivateRepoDir != null) {
                                naviaPrivateRepoDir.toURI()
                            } else {
                                uri("https://github.com/nyxchat-co/navia/releases/download")
                            }
                        patternLayout { artifact("v[revision]/[artifact]-[revision].[ext]") }
                        metadataSources { artifact() }
                    }
                }
            }
            filter { includeGroup("com.nyx") }
        }
    }
}
rootProject.name = "NyxKotlin"

include(":androidApp")
include(":app")
include(":desktopApp")
