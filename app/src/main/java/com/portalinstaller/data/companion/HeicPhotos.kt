/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.companion

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.os.Build
import androidx.annotation.RequiresApi
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.security.MessageDigest

/** What a picture's first bytes say it is. The name and type another app gives are often wrong. */
internal object PhotoFormat {
    const val HEADER_BYTES = 256
    private val heicBrands = setOf("heic", "heix", "heim", "heis", "hevc", "hevx", "hevm", "hevs", "mif1", "msf1")
    private val avifBrands = setOf("avif", "avis")
    private val heicExtensions = setOf("heic", "heif", "hif")
    private val otherExtensions = setOf("png", "webp", "gif")

    fun header(input: InputStream): ByteArray {
        val buffer = ByteArray(HEADER_BYTES)
        var filled = 0
        while (filled < buffer.size) {
            val read = input.read(buffer, filled, buffer.size - filled)
            if (read < 0) break
            filled += read
        }
        return buffer.copyOf(filled)
    }

    /** HEIC, HEIF and their animated forms. AVIF uses the same container but is another format. */
    fun isHeic(header: ByteArray): Boolean {
        if (header.size < 12 || header.ascii(4, 4) != "ftyp") return false
        val boxSize = (0..3).fold(0L) { size, i -> (size shl 8) or (header[i].toLong() and 0xff) }
        val end = minOf(boxSize, header.size.toLong()).toInt()
        val compatible = (16..end - 4 step 4).map { header.ascii(it, 4) }
        val brands = compatible + header.ascii(8, 4)
        return brands.none { it in avifBrands } && brands.any { it in heicBrands }
    }

    /** The name on the Portal, which refuses a photo whose name and bytes disagree. Only names around HEIC change. */
    fun nameFor(name: String, header: ByteArray): String {
        val extension = name.substringAfterLast('.', "").lowercase()
        if (isHeic(header)) return when (extension) {
            "jpg", "jpeg" -> name
            in heicExtensions, in otherExtensions -> name.substringBeforeLast('.') + ".jpg"
            else -> "$name.jpg"
        }
        if (extension !in heicExtensions) return name
        val actual = portalExtension(header) ?: return name
        return name.substringBeforeLast('.') + "." + actual
    }

    private fun portalExtension(header: ByteArray): String? = when {
        header.size >= 3 && header[0] == 0xff.toByte() && header[1] == 0xd8.toByte() && header[2] == 0xff.toByte() -> "jpg"
        header.ascii(1, 3) == "PNG" -> "png"
        header.ascii(0, 4) == "GIF8" -> "gif"
        header.ascii(0, 4) == "RIFF" && header.ascii(8, 4) == "WEBP" -> "webp"
        else -> null
    }

    private fun ByteArray.ascii(from: Int, count: Int): String =
        if (from + count > size) "" else String(this, from, count, Charsets.US_ASCII)
}

/** Writes the photo in the first file as an upright JPEG without a location into the second. */
fun interface HeicConverter {
    fun convert(heic: File, jpeg: File)
}

/** A HEIC photo that can't be sent. The message is shown to the person as it is. */
internal class HeicProblem(message: String, cause: Throwable? = null) : IllegalArgumentException(message, cause)

/** The Portals show no HEIC, so the phone turns such a photo into a JPEG before it is sent. */
internal object HeicPhotos {
    /** 64 MB of pixels at most. A 50-megapixel photo is read at half its width, still far more than a Portal draws. */
    const val MAX_PIXELS = 16L * 1024 * 1024
    private const val MARK_BYTES = 16
    /** With the mark at most 97 characters: a Portal takes 128, and its file system 255 bytes. */
    private const val READABLE_CHARS = 60
    private const val HEIC_PREFIX = "companion-heic-"
    private const val MAX_HEIC_BYTES = 80L * 1024 * 1024

    const val UNREADABLE = "This HEIC photo can’t be turned into a JPEG. Send it as a JPEG instead."
    const val TOO_LARGE = "This HEIC photo is too large to turn into a JPEG. Send a smaller one."
    const val OLD_ANDROID = "This phone’s Android can’t turn HEIC photos into JPEG. Send it as a JPEG instead."

    private val captureDate = Regex("""\d{4}:\d{2}:\d{2} \d{2}:\d{2}:\d{2}""")
    private val oneAtATime = Any()

    fun sampleSize(width: Int, height: Int): Int {
        var sample = 1
        while ((width / sample).toLong() * (height / sample) > MAX_PIXELS) sample++
        return sample
    }

    fun isCaptureDate(text: String): Boolean = captureDate.matches(text)

    /**
     * The name a converted photo always gets: IMG_1.jpg becomes IMG_1-<mark>.jpg, the mark being 128 bits of the HEIC's
     * SHA-256. It never meets another IMG_1.jpg, and the same photo sent again has the same name. The mark is not taken
     * from the JPEG: another Android version may write other bytes for the same photo.
     */
    fun fixedName(name: String, mark: String): String {
        // Never half an emoji: it would reach the Portal as another character.
        val readable = name.substringBeforeLast('.').take(READABLE_CHARS).dropLastWhile { it.isHighSurrogate() }
        return "$readable-$mark.jpg"
    }

    /**
     * Fills [jpeg] from the HEIC bytes of [input] and answers the photo's mark for [fixedName];
     * every failure is a [HeicProblem] and removes [jpeg].
     * Photos for several Portals are prepared side by side: only one is held in memory at a time.
     */
    fun toJpeg(input: InputStream, workDir: File, jpeg: File, converter: HeicConverter): String {
        var heic: File? = null
        var finished = false
        try {
            val copy = File.createTempFile(HEIC_PREFIX, ".tmp", workDir)
            heic = copy
            val mark = copyBounded(input, copy)
            synchronized(oneAtATime) { converter.convert(copy, jpeg) }
            if (jpeg.length() <= 0) throw HeicProblem(UNREADABLE)
            if (jpeg.length() > CompanionPhotos.MAX_IMAGE_BYTES) throw HeicProblem(TOO_LARGE)
            finished = true
            return mark
        } catch (problem: HeicProblem) {
            throw problem
        } catch (memory: OutOfMemoryError) {
            throw HeicProblem(TOO_LARGE, memory)
        } catch (error: Exception) {
            // Damaged, cut off, or a kind this phone has no decoder for; Android's own text helps nobody.
            throw HeicProblem(UNREADABLE, error)
        } finally {
            heic?.delete()
            if (!finished) jpeg.delete()
        }
    }

    /** What an app that was killed in the middle left in the cache: whole photos, with their location. */
    fun removeLeftovers(cacheDir: File, before: Long) {
        cacheDir.listFiles { file -> file.name.startsWith(HEIC_PREFIX) || file.name.startsWith(CompanionPhotos.TEMP_PREFIX) }
            ?.filter { it.lastModified() < before }?.forEach { it.delete() }
    }

    private fun copyBounded(input: InputStream, target: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        target.outputStream().use { output ->
            val buffer = ByteArray(32 * 1024)
            var bytes = 0L
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                bytes += read
                if (bytes > MAX_HEIC_BYTES) throw HeicProblem(TOO_LARGE)
                digest.update(buffer, 0, read)
                output.write(buffer, 0, read)
            }
        }
        return digest.digest().take(MARK_BYTES).joinToString("") { "%02x".format(it) }
    }
}

/** Android's own decoder: turns the photo upright (mirroring: [HeicMirror]), takes the first picture of an animated file. */
internal object AndroidHeicConverter : HeicConverter {
    private val qualities = listOf(92, 80, 60)
    private const val ROOM_FOR_DATE = 64L * 1024

    override fun convert(heic: File, jpeg: File) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) throw HeicProblem(HeicPhotos.OLD_ANDROID)
        val decoded = decode(ImageDecoder.createSource(heic))
        var plain = decoded
        try {
            // HDR photos: without the brightness map, and in the ordinary 8 bits a JPEG has.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) decoded.setGainmap(null)
            if (decoded.config != Bitmap.Config.ARGB_8888) {
                plain = decoded.copy(Bitmap.Config.ARGB_8888, false) ?: throw IOException("copy failed")
                decoded.recycle()
            }
            val flip = HeicMirror.needed(heic)
            if (flip != HeicFlip.NONE && !decoderMirrors) {
                val unturned = plain
                plain = flipped(unturned, flip)
                unturned.recycle()
            }
            write(plain, heic, jpeg)
        } finally {
            decoded.recycle()
            plain.recycle()
        }
    }

    private fun flipped(bitmap: Bitmap, flip: HeicFlip): Bitmap {
        val matrix = Matrix().apply { setScale(if (flip.sideways) -1f else 1f, if (flip.upsideDown) -1f else 1f) }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, false)
    }

    /**
     * Android 9 and 14 turn a HEIC but leave it mirrored; another version may do both. So this phone's decoder is asked
     * once, with a small mirrored picture: red comes out on the left only when it undid the mirroring itself.
     */
    private val decoderMirrors: Boolean by lazy {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && runCatching {
            val probe = decode(ImageDecoder.createSource(ByteBuffer.wrap(HeicMirror.probe())))
            try {
                val left = probe.getPixel(probe.width / 4, probe.height / 4)
                Color.red(left) > Color.green(left)
            } finally { probe.recycle() }
        }.getOrDefault(false)
    }

    @RequiresApi(Build.VERSION_CODES.P)
    private fun decode(source: ImageDecoder.Source): Bitmap =
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE)
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
            decoder.setTargetSampleSize(HeicPhotos.sampleSize(info.size.width, info.size.height))
        }

    private fun write(bitmap: Bitmap, heic: File, jpeg: File) {
        val limit = CompanionPhotos.MAX_IMAGE_BYTES - ROOM_FOR_DATE
        val quality = qualities.firstOrNull { compress(bitmap, jpeg, it); jpeg.length() <= limit }
            ?: throw HeicProblem(HeicPhotos.TOO_LARGE)
        // A fresh JPEG carries no details at all, so no location. The day goes along: Portals show "On this day".
        val taken = runCatching { ExifInterface(heic.path).getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL) }.getOrNull()
        if (taken != null && HeicPhotos.isCaptureDate(taken) && !addDate(jpeg, taken)) compress(bitmap, jpeg, quality)
    }

    private fun compress(bitmap: Bitmap, jpeg: File, quality: Int) = jpeg.outputStream().buffered().use { output ->
        if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, output)) throw IOException("compress failed")
    }

    /** False when the file may have been left half written. */
    private fun addDate(jpeg: File, taken: String): Boolean = runCatching {
        ExifInterface(jpeg.path).apply {
            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, taken)
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
            saveAttributes()
        }
    }.isSuccess
}
