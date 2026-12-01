/*
 * Records the phone app's baseline and startup profiles: which classes and
 * methods to compile ahead of time, and which to lay out first in the DEX so
 * launch reads less of it. Run it on an API 33+ emulator, never on a phone you
 * use, since it installs and uninstalls the app under test:
 *
 *   ANDROID_SERIAL=emulator-5554 ./gradlew :app:generateDevReleaseBaselineProfile
 *
 * The result lands in app/src/main/generated/baselineProfiles and is committed.
 */
plugins {
    id("com.android.test")
    id("androidx.baselineprofile")
}

android {
    namespace = "com.music.bitchord.baselineprofile"
    compileSdk = 36

    defaultConfig {
        minSdk = 28
        targetSdk = 36
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    targetProjectPath = ":app"

    flavorDimensions += "env"
    productFlavors {
        create("dev") { dimension = "env" }
        create("prod") { dimension = "env" }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

baselineProfile {
    useConnectedDevices = true
}

dependencies {
    implementation("androidx.test.ext:junit:1.3.0")
    implementation("androidx.test.uiautomator:uiautomator:2.3.0")
    implementation("androidx.benchmark:benchmark-macro-junit4:1.5.0")
}

// Hands the generator the app id of the APK under test (dev and prod differ).
androidComponents {
    onVariants { v ->
        val artifactsLoader = v.artifacts.getBuiltArtifactsLoader()
        v.instrumentationRunnerArguments.put(
            "targetAppId",
            v.testedApks.map { artifactsLoader.load(it)?.applicationId ?: "" },
        )
    }
}
