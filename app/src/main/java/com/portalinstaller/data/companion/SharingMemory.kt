/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.companion

import android.content.Context
import android.util.Log
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Portals that share their album but didn't copy from each other in time: for a day this phone sends to each of them
 * instead of waiting again. Ids only. Without [file] it lasts as long as the process.
 */
class SharingMemory(
    private val file: File? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val note: (String) -> Unit = {},
) {
    private data class Failure(val portals: Set<String>, val at: Long)
    private var failures: List<Failure>? = null

    /** Two Portals among [portals] failed each other within the last day. */
    suspend fun hasFailed(portals: Collection<String>): Boolean = onDisk {
        synchronized(this) { recent().any { portals.containsAll(it.portals) } }
    }

    suspend fun remember(portals: Set<String>): Unit = onDisk {
        synchronized(this) {
            val kept = recent().filter { it.portals != portals } + Failure(portals, clock())
            failures = kept
            save(kept)
        }
    }

    private suspend fun <T> onDisk(work: () -> T): T = if (file == null) work() else withContext(io) { work() }

    /** One from the future means that the clock was set back: it would never end. */
    private fun recent(): List<Failure> {
        val now = clock()
        return (failures ?: load()).filter { it.at <= now && now - it.at < DAY_MS }.also { failures = it }
    }

    private fun load(): List<Failure> {
        val saved = file?.takeIf { it.isFile } ?: return emptyList()
        return runCatching {
            val list = JSONArray(saved.readText())
            (0 until list.length()).map { index ->
                val entry = list.getJSONObject(index)
                val ids = entry.getJSONArray("portals")
                Failure((0 until ids.length()).map { ids.getString(it) }.toSet(), entry.getLong("at"))
            }.filter { it.portals.size > 1 }
        }.onFailure { note("unreadable, starting over: ${it.javaClass.simpleName}") }.getOrDefault(emptyList())
    }

    /** Losing it costs one more wait, so a failed write is only noted. */
    private fun save(kept: List<Failure>) {
        val target = file ?: return
        runCatching {
            val temp = File(target.parentFile, "${target.name}.tmp")
            temp.writeText(JSONArray(kept.map { JSONObject().put("portals", JSONArray(it.portals)).put("at", it.at) }).toString())
            check(temp.renameTo(target)) { "rename failed" }
        }.onFailure { note("not saved: ${it.javaClass.simpleName}") }
    }

    companion object {
        internal const val DAY_MS = 24L * 60 * 60 * 1000
        private const val TAG = "PortalSharedAlbum"
        @Volatile private var instance: SharingMemory? = null

        /** One for the share sheet and the Photos page. */
        fun get(context: Context): SharingMemory = instance ?: synchronized(this) {
            instance ?: SharingMemory(File(context.applicationContext.noBackupFilesDir, "shared-album.json"),
                note = { Log.w(TAG, it) }).also { instance = it }
        }
    }
}
