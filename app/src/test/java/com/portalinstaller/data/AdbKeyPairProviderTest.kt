/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AdbKeyPairProviderTest {
    @get:Rule val folder = TemporaryFolder()

    // Literal names on purpose: these are the files Portals have approved.
    private val privateFile get() = File(folder.root, "adbkey")
    private val publicFile get() = File(folder.root, "adbkey.pub")
    private fun pair() = privateFile.readText() to publicFile.readText()

    @Test fun aNewPhoneMakesAPairAndKeepsIt() {
        AdbKeyPairProvider.readOrCreate(folder.root)
        val first = pair()
        assertTrue(first.first.isNotBlank() && first.second.isNotBlank())
        AdbKeyPairProvider.readOrCreate(folder.root)
        assertEquals("an approved key is never replaced", first, pair())
    }

    @Test fun onlyThePublicHalfLeftMakesANewPair() = halfLeft { privateFile }

    @Test fun onlyThePrivateHalfLeftMakesANewPair() = halfLeft { publicFile }

    private fun halfLeft(missing: () -> File) {
        AdbKeyPairProvider.readOrCreate(folder.root)
        val old = pair()
        assertTrue(missing().delete())
        AdbKeyPairProvider.readOrCreate(folder.root)
        val new = pair()
        assertNotEquals("both halves are new, so they belong together", old.first, new.first)
        assertNotEquals(old.second, new.second)
    }
}
