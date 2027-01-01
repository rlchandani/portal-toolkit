/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.companion

import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.net.UnknownHostException
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PortalAddressProofTest {
    private val token = "00112233445566778899aabbccddeeff"
    private val nonce = "0f1e2d3c4b5a69788796a5b4c3d2e1f0"
    private val host = "192.168.1.20"
    private val id = "11111111-2222-4333-8444-555555555555"
    private val here = "4cbfbddd15b89185b5c421d73d2374c664332b39f09f80ccaef9163bc36912ae"

    /** The Portal's `RemoteWhereisTest` has the same values. */
    @Test fun theProofsAreTheOnesThePortalComputes() {
        assertEquals("37a2b1fb68255e671ee1bcd12d8f926ef6178c32b5df53f114663045ee57d0b6", PortalAddressProof.ask(token, nonce, host, 8723))
        assertEquals(here, PortalAddressProof.here(token, nonce, host, 8723, id))
    }

    @Test fun onlyTheSavedPortalsAnswerToThisQuestionFromThisAddressIsRight() {
        fun right(answer: JSONObject = JSONObject().put("id", id).put("here", here), token: String = this.token, nonce: String = this.nonce,
            host: String = this.host, port: Int = 8723, id: String = this.id) = PortalAddressProof.isRight(answer, token, nonce, host, port, id)
        assertTrue(right())
        assertFalse("another pairing", right(token = "f".repeat(32)))
        assertFalse("an old answer", right(nonce = "0".repeat(32)))
        assertFalse("passed on", right(host = "192.168.1.66"))
        assertFalse(right(port = 8724))
        assertFalse("another Portal", right(id = "22222222-2222-4333-8444-555555555555"))
        assertFalse(right(JSONObject().put("here", here)))
        assertFalse(right(JSONObject().put("id", id)))
        assertFalse(right(JSONObject().put("id", id).put("here", 1)))
    }

    @Test fun everyQuestionIsNew() {
        assertTrue(PortalAddressProof.newNonce().matches(Regex("[0-9a-f]{32}")))
        assertNotEquals(PortalAddressProof.newNonce(), PortalAddressProof.newNonce())
    }

    @Test fun onlyPlainAddressesAtHomeAreReplaced() {
        assertEquals(PortalAddress.Lan("10.0.0.5", 8723), PortalAddress.lan("http://10.0.0.5:8723"))
        assertEquals(PortalAddress.Lan("172.31.0.5", 80), PortalAddress.lan("http://172.31.0.5"))
        for (other in listOf("https://192.168.1.20:8723", "http://portal.local:8723", "http://192.168.1.20:8723/kitchen", "http://8.8.8.8:8723",
            "http://127.0.0.1:8723", "http://169.254.1.1:8723", "http://172.32.0.1:8723", "http://[fe80::1]:8723", PortalAddress.UNKNOWN, ""))
            assertNull(other, PortalAddress.lan(other))
    }

    @Test fun aProxySeesNothingThatGoesToAPortalAtHome() {
        val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("proxy.example", 8080))
        val selector = PortalAddress.DirectAtHome { object : ProxySelector() {
            override fun select(uri: URI?) = listOf(proxy)
            override fun connectFailed(uri: URI?, address: SocketAddress?, error: IOException?) = Unit
        } }
        for (home in listOf("http://192.168.1.20:8723/", "http://10.0.0.5:8723/", "http://portal.local:8723/", "http://portal:8723/", PortalAddress.UNKNOWN))
            assertEquals(home, listOf(Proxy.NO_PROXY), selector.select(URI(home)))
        assertEquals(listOf(proxy), selector.select(URI("https://kitchen.example/")))
        assertEquals(listOf(Proxy.NO_PROXY), PortalAddress.DirectAtHome { null }.select(URI("https://kitchen.example/")))
    }

    @Test fun aClientForPortalsIsGuardedBothWays() {
        val client = with(PortalAddress) { OkHttpClient.Builder().forPortals() }.build()
        assertTrue(client.proxySelector is PortalAddress.DirectAtHome)
        assertSame(PortalAddress.GuardedDns, client.dns)
    }

    @Test fun anAddressThatWasGivenUpIsNeitherAskedForNorShown() {
        assertThrows(UnknownHostException::class.java) { PortalAddress.GuardedDns.lookup("unknown.invalid") }
        assertNull(PortalAddress.shown(PortalAddress.UNKNOWN))
        assertEquals("http://192.168.1.20:8723", PortalAddress.shown("http://192.168.1.20:8723"))
        assertEquals("it can be saved and loaded", PortalAddress.UNKNOWN, CompanionEndpoint.normalize(PortalAddress.UNKNOWN))
    }
}
