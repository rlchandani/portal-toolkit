/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.companion

import android.content.Context
import android.content.SharedPreferences
import com.portalinstaller.data.AdbKeyPairProvider
import com.portalinstaller.data.store.PortalDataStores
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.Mockito
import org.w3c.dom.Element

/** The household key, the ADB key pair and the shell history stay out of backups and transfers, and an app update still finds the key. */
class HouseholdKeyBackupTest {
    /** Every one of these, in every section. */
    private val secrets = setOf(
        "sharedpref" to "${PrefsHouseholdKeySource.FILE}.xml",
        "file" to AdbKeyPairProvider.PRIVATE_FILE,
        "file" to AdbKeyPairProvider.PUBLIC_FILE,
        // Where preferencesDataStore keeps a store of that name, below filesDir.
        "file" to "datastore/${PortalDataStores.SHELL_HISTORY}.preferences_pb",
    )

    private fun xml(path: String): Element {
        // Unit tests run in the module folder; an IDE may run them from the repo's root.
        val file = listOf(File("src/main/$path"), File("app/src/main/$path")).first { it.isFile }
        return DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).documentElement
    }

    private fun Element.children(): List<Element> =
        (0 until childNodes.length).mapNotNull { childNodes.item(it) as? Element }

    /** Only excludes: one `include` would silently drop everything else from the backup. */
    private fun Element.excluded(): List<Pair<String, String>> = children().map {
        assertEquals("exclude", it.tagName)
        it.getAttribute("domain") to it.getAttribute("path")
    }

    @Test fun olderAndroidLeavesOnlyTheSecretsOutOfBackupAndTransfer() {
        val rules = xml("res/xml/backup_rules.xml")
        assertEquals("full-backup-content", rules.tagName)
        assertEquals(secrets, rules.excluded().toSet())
    }

    @Test fun newerAndroidLeavesOnlyTheSecretsOutOfBothWays() {
        val rules = xml("res/xml/data_extraction_rules.xml")
        assertEquals("data-extraction-rules", rules.tagName)
        assertEquals(listOf("cloud-backup", "device-transfer"), rules.children().map { it.tagName })
        rules.children().forEach { assertEquals(it.tagName, secrets, it.excluded().toSet()) }
    }

    @Test fun theManifestUsesBothRuleFiles() {
        val app = xml("AndroidManifest.xml").children().single { it.tagName == "application" }
        assertEquals("true", app.getAttribute("android:allowBackup"))
        assertEquals("@xml/backup_rules", app.getAttribute("android:fullBackupContent"))
        assertEquals("@xml/data_extraction_rules", app.getAttribute("android:dataExtractionRules"))
    }

    @Test fun anUpdatedAppReadsTheKeyWhereEarlierVersionsWroteIt() {
        val key = ByteArray(32) { (it + 3).toByte() }
        val prefs = Mockito.mock(SharedPreferences::class.java)
        Mockito.`when`(prefs.getString("k", null)).thenReturn(CompanionHousehold.hex(key))
        Mockito.`when`(prefs.getBoolean("confirmed", false)).thenReturn(true)
        val context = Mockito.mock(Context::class.java)
        Mockito.`when`(context.applicationContext).thenReturn(context)
        // Literal names on purpose: these are the ones on phones today.
        Mockito.`when`(context.getSharedPreferences("household", Context.MODE_PRIVATE)).thenReturn(prefs)

        val source = PrefsHouseholdKeySource(context)
        assertArrayEquals(key, source.peek())
        assertArrayEquals(key, source.key())
        assertTrue(source.confirmed())
        Mockito.verify(prefs, Mockito.never()).edit()
    }
}
