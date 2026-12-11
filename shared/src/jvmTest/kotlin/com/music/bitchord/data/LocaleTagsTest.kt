package com.music.bitchord.data

import kotlin.test.Test
import kotlin.test.assertEquals

class LocaleTagsTest {

    @Test
    fun explicitTranslationChoiceIsPassedThrough() {
        assertEquals("de", LocaleTags.translationTarget("de", "en-US"))
        assertEquals("zh-TW", LocaleTags.translationTarget("zh-TW", "en-US"))
    }

    @Test
    fun blankChoiceFollowsTheAppLanguage() {
        assertEquals("en", LocaleTags.translationTarget("", "en-US"))
        assertEquals("fa", LocaleTags.translationTarget("", "fa-IR"))
    }

    @Test
    fun chineseAppLanguageKeepsItsScript() {
        assertEquals("zh-TW", LocaleTags.translationTarget("", "zh-Hant-TW"))
        assertEquals("zh-CN", LocaleTags.translationTarget("", "zh-Hans"))
    }
}
