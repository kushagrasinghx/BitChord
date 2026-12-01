import org.jetbrains.kotlin.gradle.dsl.JvmTarget

/*
 * The Compose UI both applications draw from — the player first.
 *
 * On Android this module compiles against the phone's own Compose BOM (see
 * androidMain below), so its bytecode links against what the phone runs. The
 * Compose Multiplatform pin is what the JVM target, and its tests, build on.
 */
val cmp = "1.12.2"

plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("com.android.kotlin.multiplatform.library")
    id("org.jetbrains.compose")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

kotlin {
    android {
        namespace = "com.music.bitchord.sharedui"
        // Compose 1.13 requires compiling against 37.1, as app/ and tv/ do.
        compileSdk { version = release(37) { minorApiLevel = 1 } }
        minSdk = 26
        // Compose resources reach the Android build only with Android resources on.
        androidResources { enable = true }
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }

    jvm {
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_17)
        }
    }

    applyDefaultHierarchyTemplate()

    compilerOptions {
        freeCompilerArgs.add("-Xexpect-actual-classes")
    }

    sourceSets {
        // Both targets are JVMs, so the UI is written once against the JDK here
        // rather than in commonMain.
        val jvmSharedMain = create("jvmSharedMain") {
            dependsOn(commonMain.get())
        }
        androidMain.get().dependsOn(jvmSharedMain)
        jvmMain.get().dependsOn(jvmSharedMain)

        commonMain.dependencies {
            api(project(":shared"))
            api("org.jetbrains.compose.runtime:runtime:$cmp")
            api("org.jetbrains.compose.foundation:foundation:$cmp")
            api("org.jetbrains.compose.animation:animation:$cmp")
            api("org.jetbrains.compose.ui:ui:$cmp")
            api("org.jetbrains.compose.material3:material3:1.9.0")
            api("org.jetbrains.compose.material:material-icons-extended:1.7.3")
            api("org.jetbrains.compose.components:components-resources:$cmp")
            api("org.jetbrains.androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
            api("io.coil-kt.coil3:coil-compose:3.6.3")
            api("dev.chrisbanes.haze:haze:2.1.0")
            api("dev.chrisbanes.haze:haze-blur:2.1.0")
            api("dev.chrisbanes.haze:haze-blur-materials:2.1.0")
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
            implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
        }
        jvmMain.dependencies {
            api("org.jetbrains.compose.ui:ui-desktop:$cmp")
        }
        jvmTest.dependencies {
            implementation(kotlin("test"))
            implementation("junit:junit:4.13.2")
        }
        androidMain.dependencies {
            // The phone's own Compose, the same BOM as app/ and tv/: this module's Android
            // bytecode must link against what the phone runs. Compiled against CMP's older
            // androidx material3 instead, a TooltipBox overload Material 3 1.5 removed
            // NoSuchMethodError'd the moment the player queue drew.
            implementation(project.dependencies.platform("androidx.compose:compose-bom:2026.11.01"))
            // The phone's own versions, so nothing here moves them.
            implementation("androidx.activity:activity-compose:1.13.0")
            implementation("androidx.core:core-ktx:1.19.1")
            implementation("androidx.appcompat:appcompat:1.8.0")
            implementation("androidx.palette:palette-ktx:1.1.0")
        }
    }
}

compose.resources {
    publicResClass = true
    packageOfResClass = "com.music.bitchord.sharedui.resources"
    generateResClass = always
}
