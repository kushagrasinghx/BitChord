package com.music.bitchord.baselineprofile

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Cold start to the first drawn screen, a few times over. On a fresh install
 * that is onboarding rather than Home, but launch is where the profile pays:
 * everything after it has had time to JIT.
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {

    @get:Rule
    val rule = BaselineProfileRule()

    @Test
    fun startup() = rule.collect(
        packageName = InstrumentationRegistry.getArguments().getString("targetAppId")
            ?: error("targetAppId is passed by the baselineprofile plugin"),
        includeInStartupProfile = true,
    ) {
        pressHome()
        startActivityAndWait()
        device.waitForIdle()
    }
}
