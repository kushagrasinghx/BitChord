package com.music.bitchord.playback

import android.os.Build
import androidx.media3.common.C
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LoudnessCodecControllerPolicyTest {

    @Test
    fun `shouldUsePlatformLoudnessController requires Android 15+, loudness enabled, not muted on speaker, and valid session`() {
        assertTrue(
            shouldUsePlatformLoudnessController(
                sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
                loudnessEnabled = true,
                offOnSpeaker = true,
                onSpeaker = false,
                audioSessionId = 42,
            ),
        )
        assertFalse(
            shouldUsePlatformLoudnessController(
                sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
                loudnessEnabled = true,
                offOnSpeaker = false,
                onSpeaker = false,
                audioSessionId = 42,
            ),
        )
        assertFalse(
            shouldUsePlatformLoudnessController(
                sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
                loudnessEnabled = false,
                offOnSpeaker = false,
                onSpeaker = false,
                audioSessionId = 42,
            ),
        )
        assertFalse(
            shouldUsePlatformLoudnessController(
                sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
                loudnessEnabled = true,
                offOnSpeaker = true,
                onSpeaker = true,
                audioSessionId = 42,
            ),
        )
        assertFalse(
            shouldUsePlatformLoudnessController(
                sdkInt = Build.VERSION_CODES.VANILLA_ICE_CREAM,
                loudnessEnabled = true,
                offOnSpeaker = false,
                onSpeaker = false,
                audioSessionId = C.AUDIO_SESSION_ID_UNSET,
            ),
        )
    }
}
