/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.companion

import java.io.IOException
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject

/** Only where the Portals are; who is missing has its own test. */
internal suspend fun PortalFinder.find(sessions: List<CompanionSession>, unreachable: Set<String>): Map<String, String>? =
    search(sessions, unreachable)?.moved

/** A home network: what stands at each address, what the network says by name, and every request that was made. */
internal class MovedPortalsLan : CompanionTransport, CompanionDiscovery {
    /** Answers as Hearthpane's RemoteWhereis does, with the address it was reached at. */
    inner class Portal(val id: String, val name: String, val token: String, val knowsQuestion: Boolean = true) : Device {
        override fun answer(request: CompanionRequest, host: String, port: Int): CompanionResponse {
            val route = request.url.toHttpUrl().encodedPath.removePrefix("/remote/")
            if (route == "whereis") {
                val body = JSONObject(request.body!!)
                val nonce = body.getString("n")
                if (!knowsQuestion || body.getString("ask") != PortalAddressProof.ask(token, nonce, host, port)) return NOT_FOUND
                return CompanionResponse(200, JSONObject().put("ok", true).put("id", id)
                    .put("here", PortalAddressProof.here(token, nonce, host, port, id)).toString())
            }
            if (request.sessionToken != token) return CompanionResponse(401, """{"ok":false,"error":"unauthorized"}""")
            return if (route == "companion") CompanionResponse(200, """{"ok":true,"deviceId":"$id","name":"$name","capabilities":{}}""")
                else CompanionResponse(200, """{"ok":true,"np":{}}""")
        }
    }
    fun interface Device { fun answer(request: CompanionRequest, host: String, port: Int): CompanionResponse }

    val at = mutableMapOf<String, Device>()
    /** Name to address, as the network announces them. */
    val announced = mutableListOf<Pair<String, String>>()
    val requests = mutableListOf<CompanionRequest>()
    var searches = 0
    var searching = false

    override suspend fun execute(request: CompanionRequest): CompanionResponse {
        requests += request
        val url = request.url.toHttpUrl()
        return (at[url.host] ?: throw IOException("no route")).answer(request, url.host, url.port)
    }

    override fun start(onChanged: (List<DiscoveredPortal>) -> Unit, onError: (String) -> Unit) {
        searches++
        searching = true
        onChanged(announced.map { (name, host) -> DiscoveredPortal(name, "http://$host:8723") })
    }
    override fun stop() { searching = false }

    fun saved(portal: Portal, host: String) =
        CompanionSession(CompanionDevice(portal.id, portal.name, "http://$host:8723"), portal.token)
    fun finder(onWifi: () -> Boolean = { true }, io: kotlinx.coroutines.CoroutineDispatcher = kotlinx.coroutines.Dispatchers.Unconfined) =
        PortalFinder(CompanionClient(this), this, onWifi, io)

    /** Addresses that were sent [token] in any form. */
    fun sentTokenTo(token: String): List<String> = requests.filter { it.sessionToken == token || token in it.body.orEmpty() || token in it.url }
        .map { it.url.toHttpUrl().host }.distinct()

    companion object { val NOT_FOUND = CompanionResponse(404, """{"ok":false,"error":"not_found"}""") }
}
