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

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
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

    // Coil 3 network & SVG decoders on JVM Desktop
    implementation("io.coil-kt.coil3:coil-compose:3.0.4")
    implementation("io.coil-kt.coil3:coil-network-okhttp:3.0.4")
    implementation("io.coil-kt.coil3:coil-svg:3.0.4")

    // JNA for the embedded libmpv video surface (software render API)
    implementation("net.java.dev.jna:jna:5.14.0")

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
