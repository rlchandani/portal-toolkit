/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.util

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/** English is what every phone gets whose language the app doesn't have; Romanian is complete beside it. */
class AppTextsTest {
    // Unit tests run in the module folder; an IDE may run them from the repo's root.
    private val res = listOf(File("src/main/res"), File("app/src/main/res")).first { it.isDirectory }
    private val english = texts("values")
    private val romanian = texts("values-${AppLanguage.ROMANIAN.tag}")

    private fun texts(folder: String): Map<String, String> {
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File(res, "$folder/strings.xml")).documentElement
        val entries = (0 until root.childNodes.length).mapNotNull { root.childNodes.item(it) as? Element }
        assertTrue("$folder: only plain texts", entries.all { it.tagName == "string" })
        val names = entries.map { it.getAttribute("name") }
        assertEquals("$folder: no name twice", names.distinct(), names)
        return entries.associate { it.getAttribute("name") to it.textContent }
    }

    private fun placeholders(text: String): List<String> =
        Regex("""%(?:\d+\$)?[a-zA-Z]""").findAll(text).map { it.value }.toList().sorted()

    @Test fun bothLanguagesHaveTheSameTexts() {
        assertEquals("missing in Romanian", emptySet<String>(), english.keys - romanian.keys)
        assertEquals("missing in English", emptySet<String>(), romanian.keys - english.keys)
        assertTrue(english.size > 400)
    }

    @Test fun noTextIsEmptyAndBothFillInTheSameValues() {
        for (name in english.keys intersect romanian.keys) {
            assertTrue("$name in English", english.getValue(name).isNotBlank())
            assertTrue("$name in Romanian", romanian.getValue(name).isNotBlank())
            assertEquals(name, placeholders(english.getValue(name)), placeholders(romanian.getValue(name)))
        }
    }

    @Test fun theFallbackIsEnglishAndRomanianIsRomanian() {
        assertEquals("App language", english["settings_language_title"])
        assertEquals("Limba aplicatiei", romanian["settings_language_title"])
        assertEquals("Add photos", english["screensaver_add_photos"])
        assertEquals("Adauga poze", romanian["screensaver_add_photos"])
        // A second English file would only drift away from the one everybody gets.
        assertFalse(File(res, "values-en/strings.xml").exists())
    }

    @Test fun aLanguageChosenInTheAppIsHandedToAndroidAgainWhenItForgotIt() {
        assertTrue(AppLanguageManager.needsRestoring(AppLanguage.ROMANIAN, ""))
        assertTrue(AppLanguageManager.needsRestoring(AppLanguage.ENGLISH, "ro"))
        assertFalse(AppLanguageManager.needsRestoring(AppLanguage.ROMANIAN, "ro"))
        // "System language" leaves the phone's own setting alone.
        assertFalse(AppLanguageManager.needsRestoring(AppLanguage.SYSTEM, ""))
        assertFalse(AppLanguageManager.needsRestoring(AppLanguage.SYSTEM, "ro"))
    }
}
