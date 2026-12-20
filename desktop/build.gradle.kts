import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// Match sharedUi's OS-specific Compose Desktop / Skiko alignment:
// Windows stays on CMP 1.10.3 / Skiko 0.9 for Haze ShaderBrush compatibility;
// macOS and Linux align with CMP 1.12.0 / Skiko 0.150.x.
val isWindows = System.getProperty("os.name").contains("Windows", ignoreCase = true)
val cmpDesktop = if (isWindows) "1.10.3" else "1.12.0"

// fix10 fallback audio backend: JavaFX MediaPlayer (pure Java + bundled natives,
// plays AAC/m4a when mpv cannot run). Platform classifier follows the build host,
// same scheme as compose.desktop.currentOs, so CI's Windows runner gets :win.
val javafxVersion = "21.0.4"
val javafxPlatform = when {
    isWindows -> "win"
    System.getProperty("os.name").contains("Mac", ignoreCase = true) -> "mac"
    else -> "linux"
}

// fix11 primary audio backend: FFmpeg decoding in-process via bytedeco bindings
// (ported from BitChord-Desktop-Revived, GPL-3.0). No external mpv process, no IPC
// pipe. The platform classifier follows the build host, same scheme as
// compose.desktop.currentOs; the Windows jar carries ~26 MB of natives.
val javacppVersion = "1.5.12"
val ffmpegVersion = "7.1.1-1.5.12"
val ffmpegPlatform = when {
    isWindows -> "windows-x86_64"
    System.getProperty("os.name").contains("Mac", ignoreCase = true) -> "macosx-arm64"
    else -> "linux-x86_64"
}

// fix12c: ONNX Runtime for Automix analysis. Desktop installers only need the target
// platform's natives, so the official jar is re-zipped without the other platforms
// (same scheme as BitChord-Desktop-Revived's targetOnnxRuntime task, GPL-3.0).
val ortVersion = "1.20.0"
val ortArtifact = "com.microsoft.onnxruntime:onnxruntime:$ortVersion"
val ortPlatform = when {
    isWindows -> "win-x64"
    System.getProperty("os.name").contains("Mac", ignoreCase = true) -> "osx-arm64"
    else -> "linux-x64"
}
val ortDistribution by configurations.creating {
    isCanBeConsumed = false
    isTransitive = false
}
val targetOnnxRuntime by tasks.registering(Zip::class) {
    description = "Copies the official ONNX Runtime Java API and native binaries for $ortPlatform."
    archiveFileName.set("onnxruntime-$ortVersion-$ortPlatform.jar")
    destinationDirectory.set(layout.buildDirectory.dir("onnxruntime"))
    inputs.files(ortDistribution)
    from({ zipTree(ortDistribution.singleFile) })
    includeEmptyDirs = false
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
    eachFile {
        if (path.startsWith("ai/onnxruntime/native/") &&
            !path.startsWith("ai/onnxruntime/native/$ortPlatform/")
        ) {
            exclude()
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

// Bake the app version into the binary so the updater and Settings can read
// it at runtime (single source: rootProject's bitchordVersionName).
val wavrVersion = (rootProject.extra["bitchordVersionName"] as? String) ?: "0.0.0"
val wavrVersionDir = layout.buildDirectory.dir("generated/wavr-version")
val generateWavrVersion = tasks.register("generateWavrVersion") {
    outputs.dir(wavrVersionDir)
    doLast {
        val out = wavrVersionDir.get().file("com/music/wavr/desktop/Version.kt").asFile
        out.parentFile.mkdirs()
        out.writeText(
            "package com.music.wavr.desktop\n\nconst val WAVR_VERSION: String = \"$wavrVersion\"\n",
        )
    }
}
kotlin.sourceSets.named("main") {
    kotlin.srcDir(wavrVersionDir)
}
tasks.named("compileKotlin") {
    dependsOn(generateWavrVersion)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    implementation(project(":shared"))
    implementation(project(":sharedUi"))

    implementation(compose.desktop.currentOs)
    implementation("org.jetbrains.compose.ui:ui-desktop:$cmpDesktop")
    implementation("org.jetbrains.compose.runtime:runtime:$cmpDesktop")
    implementation("org.jetbrains.compose.foundation:foundation:$cmpDesktop")
    implementation("org.jetbrains.compose.animation:animation:$cmpDesktop")
    implementation("org.jetbrains.compose.ui:ui:$cmpDesktop")
    implementation("org.jetbrains.compose.material3:material3:1.7.3")
    implementation("org.jetbrains.compose.material:material-icons-extended:1.7.3")
    implementation("org.jetbrains.compose.components:components-resources:$cmpDesktop")

    // Coroutines Swing dispatcher for Compose Desktop Main thread
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // Coil 3 network & SVG decoders on JVM Desktop
    implementation("io.coil-kt.coil3:coil-compose:3.0.4")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.0.4")
    implementation("io.coil-kt.coil3:coil-svg:3.0.4")

    // JNA for the embedded libmpv video surface (software render API)
    implementation("net.java.dev.jna:jna:5.14.0")

    // fix10: JavaFX media for the fallback audio backend (JfxFallbackEngine)
    implementation("org.openjfx:javafx-base:$javafxVersion:$javafxPlatform")
    implementation("org.openjfx:javafx-graphics:$javafxVersion:$javafxPlatform")
    implementation("org.openjfx:javafx-media:$javafxVersion:$javafxPlatform")

    // fix12: ONNX runtime for Automix track analysis (declared compileOnly in :shared).
    // Compile against the official jar; ship only the host platform's natives (fix12c).
    // -Pwavr.ort.fullJar=true keeps the full multi-platform jar instead.
    add(ortDistribution.name, ortArtifact)
    if (providers.gradleProperty("wavr.ort.fullJar").orNull == "true") {
        implementation(ortArtifact)
    } else {
        compileOnly(ortArtifact)
        testCompileOnly(ortArtifact)
        runtimeOnly(files(targetOnnxRuntime))
    }

    // fix11: FFmpeg in-process decode for the primary audio backend (FfmpegAudioEngine)
    implementation("org.bytedeco:javacpp:$javacppVersion")
    implementation("org.bytedeco:ffmpeg:$ffmpegVersion")
    implementation("org.bytedeco:ffmpeg:$ffmpegVersion:$ffmpegPlatform")

    // NewPipeExtractor runtime (declared compileOnly in :shared)
    implementation("com.github.TeamNewPipe:NewPipeExtractor:v0.26.3")
    implementation("com.github.TeamNewPipe:nanojson:e9d656ddb49a412a5a0a5d5ef20ca7ef09549996")

    testImplementation(kotlin("test"))
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
}

// Keep all org.jetbrains.compose.* core UI artifacts aligned to cmpDesktop on macOS/Linux
// and 1.10.3 on Windows so Skiko / Matrix33 / ShaderBrush stay binary-compatible with :sharedUi.
configurations.all {
    resolutionStrategy.eachDependency {
        if (requested.group.startsWith("org.jetbrains.compose.") &&
            requested.name !in setOf("material3", "material3-desktop", "material-icons-extended", "material-icons-extended-desktop", "material-icons-core", "material-icons-core-desktop", "material", "material-desktop")
        ) {
            if (!isWindows && requested.version == "1.10.3") {
                useVersion(cmpDesktop)
            }
        }
    }
}

// FIX5 verification harness: `./gradlew :desktop:fix5Harness -Pfix5args="canvas"`
// or `-Pfix5args="automix /path/a.mp3 /path/b.mp3"`. See Fix5Harness.kt.
tasks.register<JavaExec>("fix5Harness") {
    description = "Runs the FIX5 canvas/automix verification harness"
    group = "verification"
    mainClass.set("com.music.wavr.desktop.Fix5HarnessKt")
    classpath = sourceSets["main"].runtimeClasspath
    (project.findProperty("fix5args") as? String)?.let { args(it.split(" ")) }
}

// Receive-from-phone verification harness:
//   ./gradlew :desktop:handoffHarness -PhandoffArgs="desktop <server>"
//   ./gradlew :desktop:handoffHarness -PhandoffArgs="desktopLocal <server> /path/tone.mp3"
//   ./gradlew :desktop:handoffHarness -PhandoffArgs="phone <server> <CODE> <videoId> <positionMs>"
// See HandoffHarness.kt.
tasks.register<JavaExec>("handoffHarness") {
    description = "Runs the Receive-from-phone verification harness against a live relay"
    group = "verification"
    mainClass.set("com.music.wavr.desktop.HandoffHarnessKt")
    classpath = sourceSets["main"].runtimeClasspath
    (project.findProperty("handoffArgs") as? String)?.let { args(it.split(" ")) }
}

compose.desktop {
    application {
        mainClass = "com.music.wavr.desktop.MainKt"

        jvmArgs(
            "-Dfile.encoding=UTF-8",
            "-Dapple.awt.application.name=wavr",
            "-Dapple.awt.application.appearance=system",
        )

        nativeDistributions {
            targetFormats(
                TargetFormat.Dmg,
                TargetFormat.Msi,
                TargetFormat.Exe,
                TargetFormat.Deb,
            )
            packageName = "wavr"
            packageVersion = (rootProject.extra["bitchordVersionName"] as? String) ?: "1.10.1"
            description = "wavr — Your music. Your wave. Open-source desktop music player (GPL-3.0, based on BitChord)."
            vendor = "wavr (fork of BitChord)"
            copyright = "GPL-3.0 · Based on BitChord by kushagrasinghx"
            licenseFile.set(rootProject.file("LICENSE"))

            // CI places platform-specific mpv binaries under desktop/resources/<os>/
            appResourcesRootDir.set(project.layout.projectDirectory.dir("resources"))

            modules(
                "java.instrument",
                "java.management",
                "java.naming",
                "java.net.http",
                "java.prefs",
                "java.sql",
                "jdk.crypto.ec",
                "jdk.unsupported",
            )

            macOS {
                bundleID = "com.music.wavr.desktop"
                dockName = "wavr"
                iconFile.set(project.file("src/main/resources/icons/wavrmark.icns").takeIf { it.exists() })
            }

            windows {
                menuGroup = "wavr"
                shortcut = true
                dirChooser = true
                perUserInstall = true
                upgradeUuid = "7e94c8f1-53a2-49b0-9f1a-4b88a7d02c1e"
                iconFile.set(project.file("src/main/resources/icons/2-wavrmark.ico"))
            }

            linux {
                packageName = "wavr"
                debMaintainer = "wavr <https://github.com/flamex111/wavr>"
                menuGroup = "AudioVideo;Audio;Player;"
                appCategory = "AudioVideo"
                iconFile.set(project.file("src/main/resources/icons/1-wavrmark.png"))
            }
        }

        buildTypes.release.proguard {
            isEnabled.set(false)
        }
    }
}

tasks.register("printHandoffCp") {
    doLast { println("CP=" + sourceSets["main"].runtimeClasspath.asPath) }
}
