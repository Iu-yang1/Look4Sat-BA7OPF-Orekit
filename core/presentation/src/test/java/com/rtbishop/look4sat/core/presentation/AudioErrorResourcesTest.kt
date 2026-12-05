package com.rtbishop.look4sat.core.presentation

import android.content.Context
import android.content.res.Configuration
import androidx.test.core.app.ApplicationProvider
import com.rtbishop.look4sat.core.domain.audio.AudioFailureCode
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AudioErrorResourcesTest {
    @Test fun everyAudioErrorIsReadableInAllSupportedLanguages() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        for (language in listOf("en", "es", "ru", "si", "tr", "uk", "zh-Hans", "zh-Hant")) {
            val localized = context.createConfigurationContext(Configuration(context.resources.configuration).apply {
                setLocale(Locale.forLanguageTag(language))
            })
            for (code in AudioFailureCode.entries) {
                val text = localized.getString(audioErrorResource(code))
                assertTrue("$language/$code must have a user-facing message", text.isNotBlank())
                assertFalse(text.contains("[audio:"))
                assertFalse(text.contains("AudioRecord.read="))
            }
        }
    }
}
