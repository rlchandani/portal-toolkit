/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.companion

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SharingMemoryTest {
    @get:Rule val folder = TemporaryFolder()
    private var now = 1_000_000L
    private fun memory(file: File? = null) = SharingMemory(file, { now }, Dispatchers.Unconfined)

    @Test fun everySetWithTheTwoThatFailedIsAffectedAndNoOther() = runTest {
        val memory = memory()
        memory.remember(setOf("a", "c"))
        assertTrue(memory.hasFailed(listOf("a", "c")))
        assertTrue(memory.hasFailed(listOf("a", "b", "c")))
        assertFalse(memory.hasFailed(listOf("a", "b")))
        assertFalse(memory.hasFailed(listOf("c")))
    }

    @Test fun itLastsADayAlsoWhenTheAppIsRestarted() = runTest {
        val file = File(folder.root, "shared-album.json")
        memory(file).remember(setOf("a", "b"))
        now += SharingMemory.DAY_MS - 1
        assertTrue(memory(file).hasFailed(listOf("a", "b")))
        now += 1
        assertFalse(memory(file).hasFailed(listOf("a", "b")))
    }

    @Test fun aNewFailureStartsTheDayAgain() = runTest {
        val memory = memory()
        memory.remember(setOf("a", "b"))
        now += SharingMemory.DAY_MS - 1
        memory.remember(setOf("b", "a"))
        now += SharingMemory.DAY_MS - 1
        assertTrue(memory.hasFailed(listOf("a", "b")))
    }

    @Test fun aClockSetBackOrADamagedFileEndsIt() = runTest {
        val file = File(folder.root, "shared-album.json")
        memory(file).remember(setOf("a", "b"))
        now -= 1
        assertFalse(memory(file).hasFailed(listOf("a", "b")))
        file.writeText("not json")
        assertFalse(memory(file).hasFailed(listOf("a", "b")))
    }
}
