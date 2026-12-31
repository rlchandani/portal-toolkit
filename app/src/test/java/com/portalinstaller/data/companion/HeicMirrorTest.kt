/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.companion

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** Which flip is left after Android's rotation. That it makes the photo upright: HeicConversionDeviceTest. */
class HeicMirrorTest {
    private val file: File = File.createTempFile("mirror", ".heic")
    private val sideways = HeicFlip(sideways = true, upsideDown = false)
    private val upsideDown = HeicFlip(sideways = false, upsideDown = true)

    @After fun cleanUp() { file.delete() }

    private fun asset(name: String): File =
        listOf(File("src/androidTest/assets/$name"), File("app/src/androidTest/assets/$name")).first { it.isFile }

    private fun neededFor(bytes: ByteArray): HeicFlip { file.writeBytes(bytes); return HeicMirror.needed(file) }

    @Test fun allEightWaysToStoreAPhotoAreUnderstood() {
        val expected = mapOf(1 to HeicFlip.NONE, 2 to sideways, 3 to HeicFlip.NONE, 4 to upsideDown,
            5 to upsideDown, 6 to HeicFlip.NONE, 7 to sideways, 8 to HeicFlip.NONE)
        assertEquals(expected, expected.keys.associateWith { HeicMirror.needed(asset("qa-turn-$it.heic")) })
    }

    @Test fun theQuestionToTheDecoderIsTheMirroredTestPicture() {
        assertArrayEquals(asset("qa-turn-2.heic").readBytes(), HeicMirror.probe())
    }

    private fun box(type: String, vararg parts: ByteArray): ByteArray {
        val content = parts.fold(ByteArray(0)) { all, part -> all + part }
        return ByteBuffer.allocate(8 + content.size).putInt(8 + content.size).put(type.toByteArray()).put(content).array()
    }
    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }
    private val quarter = box("irot", bytes(1))
    private val half = box("irot", bytes(2))
    private val leftRight = box("imir", bytes(1))
    private val topBottom = box("imir", bytes(0))

    /** Item 1 is a preview with the first turn, item 2 the photo with all of them; [wide] uses the long number forms. */
    private fun heic(vararg turns: ByteArray, wide: Boolean = false): ByteArray {
        val out = ByteArrayOutputStream()
        fun number(value: Int, long: Boolean) { if (long) out.write(ByteBuffer.allocate(4).putInt(value).array()) else out.write(bytes(value shr 8, value)) }
        fun property(index: Int) { if (wide) out.write(bytes(0x80, index)) else out.write(bytes(0x80 or index)) }
        out.write(bytes(if (wide) 1 else 0, 0, 0, if (wide) 1 else 0, 0, 0, 0, 2))
        number(1, wide); out.write(1); property(1)
        number(2, wide); out.write(turns.size); turns.indices.forEach { property(it + 1) }
        val primary = if (wide) bytes(1, 0, 0, 0, 0, 0, 0, 2) else bytes(0, 0, 0, 0, 0, 2)
        return box("ftyp", "heic".toByteArray(), bytes(0, 0, 0, 0)) +
            box("meta", bytes(0, 0, 0, 0), box("pitm", primary), box("iprp", box("ipco", *turns), box("ipma", out.toByteArray()))) +
            box("mdat", ByteArray(20))
    }

    @Test fun theOrderOfTurningAndMirroringCounts() {
        assertEquals(sideways, neededFor(heic(quarter, leftRight)))
        assertEquals(upsideDown, neededFor(heic(leftRight, quarter)))
        assertEquals(sideways, neededFor(heic(topBottom, quarter)))
        assertEquals(sideways, neededFor(heic(leftRight, half)))
        assertEquals("mirrored twice is not mirrored", HeicFlip.NONE, neededFor(heic(leftRight, leftRight)))
    }

    @Test fun onlyTheMainPictureCountsAndLongNumbersAreRead() {
        // The preview (item 1) has the first property only; were it read, this would be NONE.
        assertEquals(upsideDown, neededFor(heic(half, topBottom)))
        assertEquals(upsideDown, neededFor(heic(half, topBottom, wide = true)))
        assertEquals(upsideDown, neededFor(heic(leftRight, quarter, wide = true)))
    }

    @Test(timeout = 20_000) fun aFileMadeToKeepThePhoneBusyIsGivenUpQuickly() {
        val header = box("ftyp", "heic".toByteArray(), bytes(0, 0, 0, 0))
        fun meta(vararg lists: ByteArray) = box("meta", bytes(0, 0, 0, 0), box("pitm", bytes(0, 0, 0, 0, 0, 2)),
            box("iprp", box("ipco", leftRight), *lists))
        // Tens of thousands of lists that each claim two thousand million entries.
        val greedy = box("ipma", bytes(0, 0, 0, 0, 0x7f, 0xff, 0xff, 0xff))
        val many = ByteArray(greedy.size * 60_000) { greedy[it % greedy.size] }
        assertEquals(HeicFlip.NONE, neededFor(header + meta(many)))
        // A list ends with its own box: the entry that follows it belongs to nobody.
        val short = box("ipma", bytes(0, 0, 0, 0, 0, 0, 0, 1))
        assertEquals(HeicFlip.NONE, neededFor(header + meta(short, bytes(0, 2, 1, 0x81, 0, 0, 0, 0))))
        // Millions of empty boxes before the description.
        val empty = box("free")
        val padding = ByteArray(empty.size * 1_000_000) { empty[it % empty.size] }
        assertEquals(HeicFlip.NONE, neededFor(header + padding + heic(leftRight)))
        assertEquals("a few are fine", sideways, neededFor(header + empty + empty + heic(leftRight)))
    }

    @Test fun whatCannotBeReadIsLeftAlone() {
        val whole = asset("qa-turn-2.heic").readBytes()
        for (length in listOf(0, 5, 40, 100, 300)) assertEquals("$length", HeicFlip.NONE, neededFor(whole.copyOf(length)))
        assertEquals(HeicFlip.NONE, neededFor(ByteArray(64) { -1 }))
        assertEquals("no mirror, no turn", HeicFlip.NONE, neededFor(heic(box("ispe", ByteArray(12)))))
    }
}
