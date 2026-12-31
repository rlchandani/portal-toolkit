/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.companion

import java.io.IOException
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONObject

/**
 * Portals as the phone sees them, with the album they share. They answer like Hearthpane's photo routes; [spread] is
 * what they do by themselves: each one copies what it lacks from the others, never over a file that is there.
 */
internal class AlbumHousehold(vararg names: String) : CompanionTransport {
    class Portal(val name: String) {
        /** Name to content. A photo's content decides whether it is the same one. */
        val files = sortedMapOf<String, String>()
        var sharesAlbum = true
        var knowsSharing = true
        var takesShares = true
        var on = true
        var freeBytes = 8L * 1024 * 1024 * 1024
        var truncated = false
        /** Loses the answer after it stored the photo. */
        var losesReplies = false
        var refuses = false
        var onStored: () -> Unit = {}
        var uploads = 0
        var fresh = 0
    }

    val portals = names.associateWith { Portal(it) }
    val requests = mutableListOf<CompanionRequest>()
    fun session(name: String) = CompanionSession(CompanionDevice(name, name.uppercase(), "http://$name:8723"), "token-$name")
    operator fun get(name: String) = portals.getValue(name)

    /** [between]: only those Portals see each other. */
    fun spread(between: Collection<String> = portals.keys) {
        val sharing = portals.values.filter { it.name in between && it.on && it.sharesAlbum && it.knowsSharing }
        for (to in sharing) for (from in sharing) for ((name, content) in from.files.toMap()) {
            if (content in to.files.values) continue
            val free = (listOf(name) + (2..9).map { "${name.substringBeforeLast('.')} ($it).${name.substringAfterLast('.')}" })
                .first { it !in to.files }
            to.files[free] = content
        }
    }

    override suspend fun execute(request: CompanionRequest): CompanionResponse {
        requests += request
        val url = request.url.toHttpUrl()
        val portal = get(url.host)
        if (!portal.on) throw IOException("no route")
        return when (url.encodedPath.removePrefix("/remote/")) {
            "companion" -> ok(JSONObject().put("deviceId", portal.name))
            "settings" -> ok(JSONObject().put("settings", JSONObject().put("domains", JSONArray().put(settings(portal)))))
            "photos" -> ok(JSONObject().put("freeBytes", portal.freeBytes).put("truncated", portal.truncated)
                .put("files", JSONArray(portal.files.map { (name, content) -> JSONObject().put("name", name)
                    .put("path", "$ALBUM/$name").put("size", content.length).put("modified", 1) })))
            "photo-upload" -> upload(portal, request)
            "share" -> if (!portal.takesShares) refuse(403, "sharing_off") else {
                if (request.method == "POST") portal.fresh++
                ok(JSONObject().put("sharing", true))
            }
            else -> refuse(404, "not_found")
        }
    }

    private fun settings(portal: Portal): JSONObject {
        val controls = JSONArray().put(JSONObject().put("key", "shuffle").put("type", "bool").put("value", true))
        if (portal.knowsSharing) controls.put(JSONObject().put("key", "photoSync").put("type", "bool").put("value", portal.sharesAlbum))
        return JSONObject().put("id", "screensaver").put("controls", controls)
    }

    private fun upload(portal: Portal, request: CompanionRequest): CompanionResponse {
        val name = request.url.toHttpUrl().queryParameter("name")!!
        val content = request.upload!!.open().use { String(it.readBytes()) }
        request.onUploadProgress?.invoke(content.length.toLong())
        portal.uploads++
        if (portal.refuses) return refuse(507, "insufficient_space")
        if (name in portal.files) return refuse(409, "collision")
        portal.files[name] = content
        portal.onStored()
        if (portal.losesReplies) throw IOException("timeout")
        return ok(JSONObject().put("path", "$ALBUM/$name").put("bytes", content.length))
    }

    private fun ok(body: JSONObject) = CompanionResponse(200, body.put("ok", true).toString())
    private fun refuse(status: Int, code: String) = CompanionResponse(status, """{"ok":false,"error":"$code"}""")

    companion object { const val ALBUM = CompanionPhotos.DEFAULT_FOLDER }
}
