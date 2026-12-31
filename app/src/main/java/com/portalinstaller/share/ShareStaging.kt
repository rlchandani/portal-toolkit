/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.share

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.portalinstaller.data.companion.AndroidHeicConverter
import com.portalinstaller.data.companion.CompanionPhotos
import com.portalinstaller.data.companion.CompanionUpload
import com.portalinstaller.data.companion.HeicConverter
import com.portalinstaller.data.companion.HeicPhotos
import com.portalinstaller.data.companion.PhotoFormat
import java.io.File
import java.io.IOException
import java.io.InputStream

/** Every shared photo in its order; [refused] says by item id why some of them can't be sent. */
data class StagedPhotos(val items: List<ShareItem>, val refused: Map<String, String>)

/**
 * Shared content URIs stop being readable once the share sheet closes, so every shared photo is
 * copied into private storage first. The copy is what gets sent now, later (away from home) and on
 * "Retry"; it is deleted with the job.
 */
object ShareStaging {
    private val extensions = mapOf("image/jpeg" to "jpg", "image/png" to "png", "image/webp" to "webp", "image/gif" to "gif")
    private val contentTypes = mapOf("jpg" to "image/jpeg", "jpeg" to "image/jpeg", "png" to "image/png", "webp" to "image/webp", "gif" to "image/gif")

    /** A Portal-acceptable file name: the original when valid, otherwise `image-N.ext`. */
    fun safeName(display: String?, index: Int, mime: String?): String {
        val fallbackExt = extensions[mime?.lowercase()] ?: "jpg"
        val candidate = display?.trim().orEmpty()
        val valid = runCatching { CompanionPhotos.safeName(candidate) }.isSuccess
        if (valid) return candidate
        val ext = candidate.substringAfterLast('.', "").lowercase().takeIf { it in contentTypes } ?: fallbackExt
        val stem = candidate.substringBeforeLast('.').filter { it.isLetterOrDigit() || it in " _-" }.trim().take(100)
        val named = if (stem.isNotEmpty() && candidate.substringAfterLast('.', "").lowercase() == ext) "$stem.$ext" else "image-${index + 1}.$ext"
        return runCatching { CompanionPhotos.safeName(named) }.getOrDefault("image-${index + 1}.$fallbackExt")
    }

    fun contentType(name: String): String = contentTypes[name.substringAfterLast('.', "").lowercase()] ?: "image/jpeg"

    /**
     * Copies [uris] into [store] for [jobId]. Runs on an IO thread. A photo that can't be sent is reported and doesn't
     * hold up the others; only when none is left does this throw, with words for the person.
     */
    fun stage(context: Context, uris: List<Uri>, store: ShareJobStore, jobId: String,
        converter: HeicConverter = AndroidHeicConverter): StagedPhotos {
        val app = context.applicationContext
        val resolver = app.contentResolver
        store.prepare(jobId)
        val used = mutableSetOf<String>()
        val problems = linkedMapOf<ShareItem, Exception>()
        val items = uris.mapIndexed { index, uri ->
            val id = "p${index + 1}"
            val display = runCatching { displayName(resolver, uri) }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
            val target = store.itemFile(jobId, id)
            try {
                stagePhoto(resolver, uri, display, index, used, target, app.cacheDir, converter)
            } catch (error: Exception) {
                target.delete()
                ShareItem(id, display ?: "Photo ${index + 1}", 0).also { problems[it] = error }
            }
        }
        if (problems.isNotEmpty() && problems.size == items.size) throw nothingToSend(problems)
        return StagedPhotos(items, problems.entries.associate { (item, error) -> item.id to reason(error) })
    }

    private fun displayName(resolver: ContentResolver, uri: Uri): String? =
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            val column = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (column >= 0 && c.moveToFirst()) c.getString(column) else null
        }

    /** Fills [target] and answers the photo under its name on the Portal. */
    private fun stagePhoto(resolver: ContentResolver, uri: Uri, display: String?, index: Int, used: MutableSet<String>,
        target: File, workDir: File, converter: HeicConverter): ShareItem {
        val id = "p${index + 1}"
        val header = open(resolver, uri).use { PhotoFormat.header(it) }
        val heic = PhotoFormat.isHeic(header)
        val wanted = safeName(display?.let { PhotoFormat.nameFor(it, header) }, index, if (heic) "image/jpeg" else resolver.getType(uri))
        target.parentFile?.mkdirs()
        if (heic) {
            val mark = open(resolver, uri).use { HeicPhotos.toJpeg(it, workDir, target, converter) }
            return ShareItem(id, HeicPhotos.fixedName(wanted, mark), target.length(), fixedName = true)
        }
        open(resolver, uri).use { copy(it, target) }
        val name = if (wanted !in used) wanted
            else safeName("${wanted.substringBeforeLast('.')}-${index + 1}.${wanted.substringAfterLast('.')}", index, null)
        used += name
        return ShareItem(id, name, target.length())
    }

    private fun open(resolver: ContentResolver, uri: Uri): InputStream =
        resolver.openInputStream(uri) ?: throw IOException("The shared photo can’t be read.")

    private fun copy(input: InputStream, target: File) {
        var bytes = 0L
        target.outputStream().use { output ->
            val buffer = ByteArray(32 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                bytes += read
                require(bytes <= CompanionPhotos.MAX_IMAGE_BYTES) { "This photo is larger than the Portal’s 20 MiB limit." }
                output.write(buffer, 0, read)
            }
        }
        require(bytes > 0) { "This photo is empty." }
    }

    /** Android's own text ("Permission Denial … content://…") never reaches the screen. */
    private fun reason(error: Exception): String = when (error) {
        is IllegalArgumentException -> error.message ?: "It can’t be read on this phone."
        is SecurityException -> "Portal Toolkit wasn’t allowed to open it."
        else -> "It can’t be read on this phone."
    }

    private fun nothingToSend(problems: Map<ShareItem, Exception>): Exception {
        val (item, error) = problems.entries.first()
        // ShareFailures.readProblem has the words for a share that can't be opened at all.
        if (problems.values.none { it is IllegalArgumentException }) return error
        val which = if (problems.size == 1) "" else "None of these ${problems.size} photos can be sent. "
        return IllegalArgumentException("$which${item.name}: ${reason(error)} Nothing was sent.", error)
    }

    /** Opens the staged copy for one upload attempt. Disposing does not delete it (Retry needs it). */
    fun upload(store: ShareJobStore, job: ShareJob, item: ShareItem): CompanionUpload {
        val file: File = store.itemFile(job.id, item.id)
        // Not a transport failure: name the real cause instead of "Couldn't reach".
        require(file.isFile) { "${item.name} is no longer on this phone. Share it again." }
        return CompanionUpload(item.name, contentType(item.name), file.length()) { file.inputStream() }
    }
}
