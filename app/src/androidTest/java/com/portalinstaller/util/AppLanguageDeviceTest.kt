/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.util

import android.content.res.Configuration
import android.os.LocaleList
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.portalinstaller.R
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** Which text Android itself picks for a phone's languages. */
@RunWith(AndroidJUnit4::class)
class AppLanguageDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    private fun titleOn(languages: String): String {
        val configuration = Configuration(context.resources.configuration)
        configuration.setLocales(LocaleList.forLanguageTags(languages))
        return context.createConfigurationContext(configuration).getString(R.string.settings_language_title)
    }

    @Test fun romanianPhonesStayRomanianAndEveryOtherPhoneGetsEnglish() {
        for (languages in listOf("ro", "ro-RO", "ro-MD", "ro-RO,en-US", "de-DE,ro-RO")) assertEquals(languages, "Limba aplicatiei", titleOn(languages))
        for (languages in listOf("en-US", "de-DE", "fr-FR", "en-US,ro-RO")) assertEquals(languages, "App language", titleOn(languages))
    }
}
