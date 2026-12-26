package com.music.bitchord.ui.screens

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SpeedDialSourceTest {

    @Test
    fun recognizesSpeedDialAndListenAgainTitlesAcrossSupportedLocales() {
        listOf(
            " Speed dial ",
            "Listen again",
            "Erneut anhören",
            "Escuchar de nuevo",
            "再次收听",
            "再聽一次",
            "다시 듣기",
            "Posłuchaj ponownie",
        ).forEach { assertTrue(isSpeedDialSource(it), it) }
    }

    @Test
    fun doesNotHideUnrelatedHomeShelves() {
        assertFalse(isSpeedDialSource("Quick picks"))
        assertFalse(isSpeedDialSource("Recently played"))
    }
}
