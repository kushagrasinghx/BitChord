package com.music.bitchord.playback

import androidx.media3.common.Player
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaSessionAuthorizationTest {

    @Test
    fun `own app and system media controllers are allowed`() {
        assertTrue(isControllerAllowed("com.music.bitchord", "com.music.bitchord", false, false, false))
        assertTrue(isControllerAllowed("com.android.systemui", "com.music.bitchord", false, false, false))
        assertTrue(isControllerAllowed("com.google.android.projection.gearhead", "com.music.bitchord", false, false, false))
    }

    @Test
    fun `automotive and trusted controllers keep working`() {
        assertTrue(isControllerAllowed("vendor.car", "com.music.bitchord", false, true, false))
        assertTrue(isControllerAllowed("vendor.companion", "com.music.bitchord", false, false, true))
        assertTrue(isControllerAllowed("vendor.trusted", "com.music.bitchord", true, false, false))
    }

    @Test
    fun `an unknown third-party app gets no full access`() {
        assertFalse(isControllerAllowed("com.example.malware", "com.music.bitchord", false, false, false))
        // A media surface such as a dynamic-island overlay is not full-access
        // either; it connects transport-only instead of being rejected.
        assertFalse(isControllerAllowed("com.sameerasw.essentials", "com.music.bitchord", false, false, false))
    }

    @Test
    fun `transport-only controllers can play pause skip and seek`() {
        assertTrue(Player.COMMAND_PLAY_PAUSE in TRANSPORT_ONLY_PLAYER_COMMANDS)
        assertTrue(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM in TRANSPORT_ONLY_PLAYER_COMMANDS)
        assertTrue(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM in TRANSPORT_ONLY_PLAYER_COMMANDS)
        assertTrue(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM in TRANSPORT_ONLY_PLAYER_COMMANDS)
    }

    @Test
    fun `transport-only controllers cannot replace the queue or release the player`() {
        assertFalse(Player.COMMAND_SET_MEDIA_ITEM in TRANSPORT_ONLY_PLAYER_COMMANDS)
        assertFalse(Player.COMMAND_CHANGE_MEDIA_ITEMS in TRANSPORT_ONLY_PLAYER_COMMANDS)
        assertFalse(Player.COMMAND_RELEASE in TRANSPORT_ONLY_PLAYER_COMMANDS)
        assertFalse(Player.COMMAND_SET_SHUFFLE_MODE in TRANSPORT_ONLY_PLAYER_COMMANDS)
        assertFalse(Player.COMMAND_SET_REPEAT_MODE in TRANSPORT_ONLY_PLAYER_COMMANDS)
        assertFalse(Player.COMMAND_SET_VOLUME in TRANSPORT_ONLY_PLAYER_COMMANDS)
    }
}
