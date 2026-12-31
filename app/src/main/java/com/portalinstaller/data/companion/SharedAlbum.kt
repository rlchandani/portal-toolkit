/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.companion

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/** A photo as the Portal that got it stored it. The others copy it under this name, or as "name (2).jpg". */
data class SharedPhoto(val name: String, val bytes: Long)

/** What a Portal says about the album it shares with the others, just before photos are sent. */
sealed interface AlbumLook {
    data class Shared(val photos: List<CompanionPhoto>, val freeBytes: Long, val complete: Boolean) : AlbumLook
    /** It doesn't share its album: turned off, an older version, or its photos go to another folder. */
    data object Separate : AlbumLook
    /** It couldn't be asked. */
    data object Unknown : AlbumLook
}

/**
 * Who gets photos from this phone and who copies them. The first of [members] is sent each new photo, the others follow.
 * [on] without members: the Portals do share, but each one is sent its photos; a copy may still come by the other way.
 */
class SharingPlan(val on: Boolean, val members: List<String> = emptyList(), private val namesInUse: Set<String> = emptySet()) {
    /**
     * Only a photo whose name none of the Portals uses may follow. An old one may have been deleted at a Portal, which then never
     * copies it again, and a file that was there before must not be taken for the copy.
     */
    fun isNew(name: String): Boolean = name.lowercase() !in namesInUse

    /** The same Portals, each sent its photos. */
    fun direct(): SharingPlan = SharingPlan(on, emptyList(), namesInUse)

    companion object { val OFF = SharingPlan(on = false) }
}

/** The album the Portals of a household keep the same by themselves (Hearthpane: "Share photos between Portals"). */
class SharedAlbum(private val client: CompanionClient) {
    suspend fun look(session: CompanionSession): AlbumLook =
        if (!isUsedBy(session.device)) AlbumLook.Separate
        else withTimeoutOrNull(LOOK_MS) { ask(session) } ?: AlbumLook.Unknown

    private suspend fun ask(session: CompanionSession): AlbumLook =
        try {
            val serverId = client.get(session, "companion").optString("deviceId")
            when {
                // Another Portal has this address now: whatever it holds says nothing about this one.
                serverId.isNotBlank() && !session.device.id.startsWith("legacy:") && serverId != session.device.id -> AlbumLook.Unknown
                !isSharing(session) -> AlbumLook.Separate
                else -> {
                    val listing = client.photosExact(session, CompanionPhotos.DEFAULT_FOLDER)
                    AlbumLook.Shared(CompanionPhotos.parse(listing), listing.optLong("freeBytes"), !listing.optBoolean("truncated"))
                }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { AlbumLook.Unknown }

    private suspend fun isSharing(session: CompanionSession): Boolean {
        val settings = try { client.settingsForValidation(session, SETTINGS_DOMAIN) }
            catch (error: CompanionException) { if (error.error.status == 404) return false else throw error }
        return CompanionParser.settings(settings).firstOrNull { it.id == SETTINGS_DOMAIN }
            ?.controls?.firstOrNull { it.key == SHARING_KEY }?.value == true
    }

    /** Where this Portal has each of [photos] that it holds; null when it can't be asked. */
    suspend fun find(session: CompanionSession, photos: Collection<SharedPhoto>): Map<SharedPhoto, String>? = try {
        val there = CompanionPhotos.parse(client.photosExact(session, CompanionPhotos.DEFAULT_FOLDER))
        photos.mapNotNull { photo ->
            there.firstOrNull { it.size == photo.bytes && isCopy(it.path.substringAfterLast('/'), photo.name) }?.let { photo to it.path }
        }.toMap()
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { null }

    /**
     * Which of [photos] this Portal had and has no more: someone deleted them there. Sent to another Portal, they would
     * come back. Empty when it can't be asked or doesn't list everything.
     */
    suspend fun gone(session: CompanionSession, photos: Collection<SharedPhoto>): Set<SharedPhoto> = try {
        val listing = client.photosExact(session, CompanionPhotos.DEFAULT_FOLDER)
        val names = CompanionPhotos.parse(listing).map { it.path.substringAfterLast('/') }
        if (listing.optBoolean("truncated")) emptySet()
        else photos.filter { photo -> names.none { isCopy(it, photo.name) } }.toSet()
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { emptySet() }

    suspend fun answers(session: CompanionSession): Boolean = find(session, emptyList()) != null

    suspend fun find(session: CompanionSession, photo: SharedPhoto): String? = find(session, listOf(photo))?.get(photo)

    companion object {
        /** For less than this, all photos together, sending to each Portal is quicker than waiting for the others to follow. */
        const val WORTH_SHARING_BYTES = 5_000_000L
        /** The photos don't wait longer for a Portal that may be off. */
        private const val LOOK_MS = 4_000L
        /** How often a Portal that follows is asked whether the photo is there. */
        const val POLL_MS = 5_000L
        /**
         * Portals tell each other at once, or a minute later when they were just busy with each other, and fetch one photo
         * at a time. After this long without anything new the phone sends the rest itself.
         */
        const val PATIENCE_MS = 150_000L
        /** A Portal copies nothing when this much wouldn't stay free. */
        internal const val SPARE_BYTES = 512L * 1024 * 1024
        /** A Portal lists this many photos. With more, nobody can see whether a new one came. */
        internal const val MAX_LISTED = 500
        private const val SETTINGS_DOMAIN = "screensaver"
        private const val SHARING_KEY = "photoSync"

        fun isUsedBy(device: CompanionDevice): Boolean =
            runCatching { CompanionPhotos.exactFolder(device.photoFolder) }.getOrNull() == CompanionPhotos.DEFAULT_FOLDER

        /** [looks] of every chosen Portal, in the order in which one is picked to get the photos. */
        fun plan(looks: Map<String, AlbumLook>, photos: Int, bytes: Long): SharingPlan {
            val shared = looks.mapNotNull { (id, look) -> (look as? AlbumLook.Shared)?.let { id to it } }
            if (shared.isEmpty() || looks.values.any { it is AlbumLook.Separate }) return SharingPlan.OFF
            val able = shared.filter { (_, album) ->
                album.complete && album.photos.size + photos <= MAX_LISTED && album.freeBytes >= bytes + SPARE_BYTES
            }
            return SharingPlan(on = true, members = if (able.size < 2) emptyList() else able.map { it.first },
                namesInUse = shared.flatMap { (_, album) -> album.photos.map { it.path.substringAfterLast('/').lowercase() } }.toSet())
        }

        /** The name itself, or "beach (2).jpg" for "beach.jpg": what a Portal calls a copy when the name is taken. */
        internal fun isCopy(candidate: String, name: String): Boolean {
            if (candidate == name) return true
            val stem = name.substringBeforeLast('.') + " ("
            val end = ")." + name.substringAfterLast('.')
            if (!candidate.startsWith(stem) || !candidate.endsWith(end)) return false
            val number = candidate.removePrefix(stem).removeSuffix(end)
            return number.isNotEmpty() && number.all { it in '0'..'9' }
        }
    }
}
