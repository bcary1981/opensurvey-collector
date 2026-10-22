// SPDX-FileCopyrightText: 2026 Brandon Cary
// SPDX-License-Identifier: GPL-3.0-or-later

import groovy.json.JsonSlurper
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import java.util.zip.ZipFile

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.licensee)
}

android {
    namespace = "org.opensurvey.collector"
    compileSdk = 35

    defaultConfig {
        // Working name and ID; change both once the product name is decided.
        applicationId = "org.opensurvey.collector"
        minSdk = 26
        targetSdk = 35
        // Release builds take these from the git tag (see .github/workflows/release.yml).
        versionCode = (findProperty("appVersionCode") as String?)?.toInt() ?: 1
        versionName = (findProperty("appVersionName") as String?) ?: "0.1.0-dev"
    }

    // The release key lives only in GitHub Actions secrets (and the owner's offline backup).
    // Without it, release builds are left unsigned; debug builds use the local debug key.
    val releaseKeystore = System.getenv("RELEASE_KEYSTORE_FILE")
    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = file(releaseKeystore)
                storePassword = System.getenv("RELEASE_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("RELEASE_KEY_ALIAS")
                keyPassword = System.getenv("RELEASE_KEY_PASSWORD")
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            if (releaseKeystore != null) signingConfig = signingConfigs.getByName("release")
        }
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// License gate: the build fails if any library shipped in the APK has a license not listed here.
// Adding a license or an exception is a project decision: see CONTRIBUTING.md, "Licensing".
licensee {
    allow("Apache-2.0")
    allow("MIT")
    allow("BSD-2-Clause")
    allow("BSD-3-Clause")
    // JitPack's generated POM has no <licenses>; the project's LICENSE.txt is MIT.
    allowDependency("com.github.mik3y", "usb-serial-for-android", "3.11.0") {
        because("MIT: https://github.com/mik3y/usb-serial-for-android/blob/master/LICENSE.txt")
    }
    // Bundles the report so the About tab can list every library and its license.
    bundleAndroidAsset = true
}

dependencies {
    implementation(project(":platform-gnss"))
    implementation(project(":data"))
    implementation(project(":core-io"))
    implementation(project(":core-design"))
    implementation(project(":core-pipeline"))
    implementation(project(":core-instruments"))
    implementation(project(":platform-opus"))
    implementation(libs.maplibre.android)
    implementation(libs.androidx.exifinterface)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
}

// --- Third-party notices -------------------------------------------------------------------------
// MIT and BSD licenses (and Apache NOTICE files) require their notices to travel with the app.
// 1. Each variant copies the LICENSE/NOTICE files that its libraries ship inside them into the
//    APK's assets (notices/extracted), and the About screen shows them with notices/licenses.
// 2. verifyThirdPartyNotices fails the build if a library whose license isn't Apache-2.0 has no
//    license text: neither its own (extracted) nor a file in assets/notices/licenses named
//    <groupId>.txt or <groupId>__<artifactId>.txt.

abstract class ThirdPartyNoticesTask : DefaultTask() {
    /** "group:artifact:version|/path/to/classes.jar" for every library in the variant. */
    @get:Input abstract val artifacts: ListProperty<String>
    @get:InputFiles @get:PathSensitive(PathSensitivity.NONE) abstract val files: ConfigurableFileCollection
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun extract() {
        val out = outputDir.get().asFile.resolve("notices/extracted")
        out.deleteRecursively(); out.mkdirs()
        val wanted = Regex("""(?i)^(META-INF/)?[^/]*(LICENSE|LICENCE|NOTICE|COPYING)[^/]*$""")
        val index = StringBuilder()
        var scanned = 0
        for (line in artifacts.get().sorted()) {
            val id = line.substringBefore('|')
            val file = File(line.substringAfter('|'))
            if (!file.isFile) continue
            scanned++
            val found = runCatching {
                ZipFile(file).use { zip ->
                    zip.entries().asSequence()
                        .filter { !it.isDirectory && wanted.matches(it.name) && !it.name.endsWith(".class") && it.size in 1L..300_000L }
                        .map { e -> e.name to zip.getInputStream(e).use { String(it.readBytes(), Charsets.UTF_8) } }
                        .toList()
                }
            }.getOrDefault(emptyList())
            if (found.isEmpty()) continue
            val text = found.joinToString("\n\n") { (name, body) -> "--- $name ---\n${body.trim()}" }
            File(out, id.replace(Regex("[^A-Za-z0-9._-]"), "_") + ".txt").writeText("$id\n\n$text\n")
            index.append(id).append('\n')
        }
        File(out, "index.txt").writeText(index.toString())
        File(outputDir.get().asFile, "notices-scanned.txt").writeText(scanned.toString())
    }
}

abstract class VerifyThirdPartyNoticesTask : DefaultTask() {
    @get:InputFiles abstract val licenseeReports: ConfigurableFileCollection
    @get:InputDirectory abstract val manualNotices: DirectoryProperty
    @get:InputFiles abstract val extracted: ConfigurableFileCollection

    @TaskAction
    fun verify() {
        val manual = manualNotices.get().asFile.list().orEmpty().toSet()
        val scanned = extracted.files.filter { it.name == "notices-scanned.txt" }.sumOf { it.readText().trim().toIntOrNull() ?: 0 }
        val extractedIds = extracted.files.filter { it.name == "index.txt" }.flatMap { it.readLines() }.map { it.substringBeforeLast(':') }.toSet()
        val missing = sortedSetOf<String>()
        val covers = sortedSetOf<String>()
        var count = 0
        for (report in licenseeReports.files.filter { it.name == "artifacts.json" }) {
            @Suppress("UNCHECKED_CAST")
            val list = JsonSlurper().parse(report) as List<Map<String, Any?>>
            for (a in list) {
                count++
                val group = a["groupId"] as String
                val artifact = a["artifactId"] as String
                val spdx = (a["spdxLicenses"] as? List<Map<String, Any?>>).orEmpty().map { it["identifier"] as String }
                val unknown = (a["unknownLicenses"] as? List<*>).orEmpty()
                val apacheOnly = spdx.isNotEmpty() && unknown.isEmpty() && spdx.all { it == "Apache-2.0" }
                if (apacheOnly) continue // the Apache-2.0 text is bundled once; NOTICE files are extracted
                val covered = "$group.txt" in manual || "${group}__$artifact.txt" in manual || "$group:$artifact" in extractedIds
                val how = when {
                    "${group}__$artifact.txt" in manual -> "${group}__$artifact.txt"
                    "$group.txt" in manual -> "$group.txt"
                    "$group:$artifact" in extractedIds -> "its own LICENSE file"
                    else -> null
                }
                if (how == null) missing += "$group:$artifact:${a["version"]} (${(spdx + unknown.map { "unknown" }).joinToString().ifEmpty { "no license" }})"
                else covers += "$group:$artifact (${spdx.joinToString().ifEmpty { "unlisted" }}) by $how"
            }
        }
        if (count == 0) throw GradleException("No license report found; run the licensee task first.")
        if (missing.isNotEmpty()) throw GradleException(
            "These libraries need their license text shipped in the app. Add the project's LICENSE file as " +
                "app/src/main/assets/notices/licenses/<groupId>__<artifactId>.txt:\n" + missing.joinToString("\n"),
        )
        val summary = "All $count libraries covered: Apache-2.0 text bundled; $scanned packages scanned, ${extractedIds.size} libraries ship their own LICENSE/NOTICE files (copied in); non-Apache: " +
            covers.joinToString("; ").ifEmpty { "none" }
        logger.lifecycle("Third-party notices: $summary")
        // Shown on the CI run page.
        if (System.getenv("GITHUB_ACTIONS") == "true") println("::notice title=Third-party notices::" + summary.replace("%", "%25"))
    }
}

val extractNoticeTasks = mutableListOf<TaskProvider<ThirdPartyNoticesTask>>()
androidComponents {
    onVariants { variant ->
        val view = variant.runtimeConfiguration.incoming.artifactView {
            lenient(true)
            attributes { attribute(Attribute.of("artifactType", String::class.java), "android-classes-jar") }
        }
        val task = tasks.register<ThirdPartyNoticesTask>("${variant.name}ThirdPartyNotices") {
            artifacts.set(view.artifacts.resolvedArtifacts.map { all ->
                all.filter { it.id.componentIdentifier !is ProjectComponentIdentifier }
                    .map { "${it.id.componentIdentifier.displayName}|${it.file.absolutePath}" }
            })
            files.from(view.files)
            outputDir.set(layout.buildDirectory.dir("generated/notices/${variant.name}"))
        }
        variant.sources.assets?.addGeneratedSourceDirectory(task, ThirdPartyNoticesTask::outputDir)
        extractNoticeTasks += task
    }
}

val verifyThirdPartyNotices by tasks.registering(VerifyThirdPartyNoticesTask::class) {
    dependsOn("licensee")
    dependsOn(provider { extractNoticeTasks.toList() })
    licenseeReports.from(layout.buildDirectory.dir("reports/licensee").map { it.asFileTree })
    manualNotices.set(layout.projectDirectory.dir("src/main/assets/notices/licenses"))
    extracted.from(provider { extractNoticeTasks.map { t -> t.flatMap { it.outputDir }.map { it.asFileTree } } })
}
tasks.named("check") { dependsOn(verifyThirdPartyNotices) }
