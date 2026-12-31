package com.rtbishop.look4sat.feature.settings

import org.junit.Assert.assertEquals
import org.junit.Test

class LanguagePickerTest {
    @Test fun systemDefaultIsDistinctFromExplicitLanguage() {
        assertEquals("", languageOption(""))
        assertEquals("en-US", languageOption("en-GB"))
        for (tag in listOf("es", "ru", "si", "tr", "uk")) assertEquals(tag, languageOption(tag))
    }

    @Test fun matchBothScriptAndRegionFromSystemSettings() {
        for (tag in listOf("zh-Hant", "zh-TW", "zh-HK", "zh-MO")) assertEquals("zh-TW", languageOption(tag))
        for (tag in listOf("zh", "zh-Hans", "zh-CN", "zh-SG")) assertEquals("zh-CN", languageOption(tag))
    }
}
