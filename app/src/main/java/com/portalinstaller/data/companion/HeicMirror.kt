/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.companion

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.Base64

/** How a picture must still be flipped after it was rotated. */
internal data class HeicFlip(val sideways: Boolean, val upsideDown: Boolean) {
    companion object { val NONE = HeicFlip(sideways = false, upsideDown = false) }
}

/**
 * Reads from a HEIC's description whether its main picture is stored mirrored. Android's decoder obeys the rotation
 * (`irot`) but, at least up to 14, not the mirroring (`imir`), and offers no way to ask for it.
 */
internal object HeicMirror {
    /** The description of a phone photo is a few kilobytes; anything far beyond is not worth reading into memory. */
    private const val MAX_META_BYTES = 1024 * 1024
    /** A photo has a handful of boxes at the top; a file made of millions of tiny ones is not read to its end. */
    private const val MAX_TOP_BOXES = 1000
    private const val FULL_BOX_HEADER = 4

    /** What the rotation alone leaves undone. A file that can't be understood is left as Android shows it. */
    fun needed(heic: File): HeicFlip = runCatching { meta(heic)?.let(::flipAfterRotation) }.getOrNull() ?: HeicFlip.NONE

    /** One box: its type and where its content lies. */
    private class Box(val type: String, val start: Int, val end: Int)

    private fun meta(heic: File): ByteBuffer? = RandomAccessFile(heic, "r").use { file ->
        var at = 0L
        var seen = 0
        while (at + 8 <= file.length() && seen++ < MAX_TOP_BOXES) {
            file.seek(at)
            val shortSize = file.readInt().toLong() and 0xffffffffL
            val type = ByteArray(4).also { bytes -> file.readFully(bytes) }.toString(Charsets.US_ASCII)
            val header = if (shortSize == 1L) 16 else 8
            val size = when (shortSize) { 1L -> file.readLong(); 0L -> file.length() - at; else -> shortSize }
            if (size < header || size > file.length() - at) return null
            if (type == "meta") {
                val length = size - header
                if (length > MAX_META_BYTES) return null
                return ByteBuffer.wrap(ByteArray(length.toInt()).also { bytes -> file.readFully(bytes) })
            }
            at += size
        }
        null
    }

    private fun flipAfterRotation(meta: ByteBuffer): HeicFlip {
        val parts = boxes(meta, FULL_BOX_HEADER, meta.limit())
        val pitm = parts.first { it.type == "pitm" }
        val primary = if (meta.version(pitm) == 0) meta.short(pitm.start + 4) else meta.getInt(pitm.start + 4)
        val iprp = parts.first { it.type == "iprp" }.let { boxes(meta, it.start, it.end) }
        val properties = iprp.first { it.type == "ipco" }.let { boxes(meta, it.start, it.end) }
        val turns = iprp.filter { it.type == "ipma" }.flatMap { associations(meta, it, primary) }.mapNotNull { properties.getOrNull(it - 1) }
        // The turns apply in the order given. A flip before a quarter turn is the other flip after it.
        return turns.fold(HeicFlip.NONE) { flip, turn ->
            val value = if (turn.start < turn.end) meta.byte(turn.start) else 0
            when {
                turn.type == "irot" && value and 1 == 1 -> HeicFlip(sideways = flip.upsideDown, upsideDown = flip.sideways)
                turn.type == "imir" && value and 1 == 1 -> flip.copy(sideways = !flip.sideways)
                turn.type == "imir" -> flip.copy(upsideDown = !flip.upsideDown)
                else -> flip
            }
        }
    }

    /** The numbers (from 1) of the properties of [item], in their order. Never reads on past [ipma], whatever it claims. */
    private fun associations(meta: ByteBuffer, ipma: Box, item: Int): List<Int> {
        val wideItem = meta.version(ipma) >= 1
        val wideIndex = meta.byte(ipma.start + 3) and 1 == 1
        val found = mutableListOf<Int>()
        var at = ipma.start + 8
        var items = meta.getInt(ipma.start + 4)
        while (items-- > 0 && at < ipma.end) {
            val id = if (wideItem) meta.getInt(at) else meta.short(at)
            at += if (wideItem) 4 else 2
            var count = meta.byte(at++)
            while (count-- > 0 && at < ipma.end) {
                val index = if (wideIndex) meta.short(at) and 0x7fff else meta.byte(at) and 0x7f
                at += if (wideIndex) 2 else 1
                if (id == item) found += index
            }
        }
        return found
    }

    private fun boxes(data: ByteBuffer, start: Int, end: Int): List<Box> {
        val found = mutableListOf<Box>()
        var at = start
        while (at + 8 <= end) {
            val shortSize = data.getInt(at).toLong() and 0xffffffffL
            val type = String(ByteArray(4) { data.get(at + 4 + it) }, Charsets.US_ASCII)
            val header = if (shortSize == 1L) 16 else 8
            if (at + header > end) break
            val size = when (shortSize) { 1L -> data.getLong(at + 8); 0L -> (end - at).toLong(); else -> shortSize }
            if (size < header || size > end - at) break
            found += Box(type, at + header, at + size.toInt())
            at += size.toInt()
        }
        return found
    }

    private fun ByteBuffer.version(box: Box): Int = byte(box.start)
    private fun ByteBuffer.byte(at: Int): Int = get(at).toInt() and 0xff
    private fun ByteBuffer.short(at: Int): Int = getShort(at).toInt() and 0xffff

    /** A generated picture, red and green over blue and white, stored mirrored: qa-turn-2.heic of the device tests. */
    fun probe(): ByteArray = Base64.getDecoder().decode(PROBE)

    private const val PROBE =
        "AAAAJGZ0eXBoZWljAAAAAG1pZjFNaVBybWlhZk1pSEJoZWljAAABy21ldGEAAAAAAAAAIWhkbHIAAAAAAAAAAHBpY3QAAAAAAAAAAAAA" +
        "AAAAAAAAJGRpbmYAAAAcZHJlZgAAAAAAAAABAAAADHVybCAAAAABAAAADnBpdG0AAAAAAAEAAAA4aWluZgAAAAAAAgAAABVpbmZlAgAA" +
        "AAABAABodmMxAAAAABVpbmZlAgAAAQACAABFeGlmAAAAABppcmVmAAAAAAAAAA5jZHNjAAIAAQABAAAA7mlwcnAAAADMaXBjbwAAABNj" +
        "b2xybmNseAACAAIABoAAAAAMY2xsaQDLAEAAAAAUaXNwZQAAAAAAAAHgAAACgAAAAAlpcm90AAAAAAlpbWlyAQAAABBwaXhpAAAAAAMI" +
        "CAgAAABvaHZjQwEDcAAAALAAAAAAAFrwAPz9+PgAAAsDoAABABdAAQwB//8DcAAAAwCwAAADAAADAFpwJKEAAQAhQgEBA3AAAAMAsAAA" +
        "AwAAAwBaoA8IAoFiHuRZVNwICBgCogABAAlEAcBhcshEU2QAAAAaaXBtYQAAAAAAAAABAAEHgQIDBoeEhQAAACxpbG9jAAAAAEQAAAIA" +
        "AQAAAAEAAAIjAAAA+gACAAAAAQAAAf8AAAAkAAAAAW1kYXQAAAAAAAABLgAAAAZFeGlmAABNTQAqAAAACAABARIAAwAAAAEAAgAAAAAA" +
        "AAAAAPYoAa+FDUHmllEkkEDwjiiiiiCCQEaBfP/F///lC//+0N8+xb9npR7JQJ6l/f/qZ1pdAq/P32zko6LcACBgPm3F/OOKi/LQcmY9" +
        "AAAq4CKxYiPtYp4X2SAAAGTACq9eothFKJmAAAzIAuHwigAPYkAAI6AD0sAAAb0sACRgAAADAAA3+AAaMAAAAwADAnAE1AAAAwAgoACz" +
        "gAAAAwCwWApoLkx+//pQPkfRn8/57SYAAM8rtsRJ/2L3Y4dnvB+dAAAH+AAAAwM4ggq4AAAJy0ImAAAdqQxYAABZOjngAADPwOyAAAF+" +
        "gpIAAx+HNAAE4e5oAAeCXJA="
}
