/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.companion

import com.portalinstaller.data.companion.PortalAddress.forPortals
import com.portalinstaller.update.OtaHttp
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.ServerSocket
import java.net.SocketAddress
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** A proxy set for the Wi-Fi must never read a pairing's token. */
class PortalProxyTest {
    private val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("proxy.example", 8080))

    private class Always(private val proxy: Proxy) : ProxySelector() {
        override fun select(uri: URI?): List<Proxy> = listOf(proxy)
        override fun connectFailed(uri: URI?, address: SocketAddress?, error: IOException?) = Unit
    }

    @Test fun onlyHttpsMayAskForAProxyWhateverTheHostIsCalled() {
        val selector = PortalAddress.NoProxyForHttp { Always(proxy) }
        val hosts = listOf("192.168.1.20", "10.0.0.5", "172.16.0.5", "100.64.0.7", "169.254.3.4", "8.8.8.8", "[fe80::1]", "[fd00::5]",
            "portal", "portal.local", "kitchen.lan", "kitchen.home.arpa", "kitchen.fritz.box", "kitchen.example.com", "unknown.invalid")
        for (host in hosts) for (port in listOf("", ":8723", ":443")) {
            assertEquals("http $host$port", listOf(Proxy.NO_PROXY), selector.select(URI("http://$host$port/remote/companion")))
            assertEquals("https $host$port", listOf(proxy), selector.select(URI("https://$host$port/remote/companion")))
        }
        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("HTTP://kitchen.lan/")))
        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("socket://kitchen.lan:8723")))
        assertEquals(listOf(Proxy.NO_PROXY), selector.select(null))
        assertEquals("no selector on this phone", listOf(Proxy.NO_PROXY), PortalAddress.NoProxyForHttp { null }.select(URI("https://kitchen.example/")))
    }

    /** Keeps the head of every request and answers it with [status]. */
    private class Listener(private val status: String) : Closeable {
        private val server = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        val heads = CopyOnWriteArrayList<String>()
        init {
            thread(isDaemon = true) {
                while (true) {
                    val socket = try { server.accept() } catch (_: IOException) { return@thread }
                    try {
                        socket.use {
                            it.soTimeout = 5_000
                            val reader = it.getInputStream().bufferedReader()
                            heads += generateSequence { reader.readLine() }.takeWhile { line -> line.isNotEmpty() }.joinToString("\n")
                            it.getOutputStream().write("HTTP/1.1 $status\r\nContent-Length: 2\r\nConnection: close\r\n\r\n{}".toByteArray())
                        }
                    } catch (_: IOException) { /* the client went away; the test looks at what arrived */ }
                }
            }
        }
        override fun close() = server.close()
    }

    private fun call(client: OkHttpClient, url: String): Int? = try {
        client.newCall(Request.Builder().url(url).header("Authorization", "Bearer secret-token").build()).execute().use { it.code }
    } catch (_: IOException) { null }

    @Test fun aRealRequestGoesPastTheProxyAndHttpsShowsItOnlyWhereTo() {
        Listener("200 OK").use { portal ->
            Listener("403 Forbidden").use { wifi ->
                val client = OkHttpClient.Builder().callTimeout(10, TimeUnit.SECONDS)
                    .forPortals { Always(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", wifi.port))) }.build()
                assertEquals(200, call(client, "http://127.0.0.1:${portal.port}/remote/companion"))
                assertEquals(1, portal.heads.size)
                assertTrue("the proxy saw: ${wifi.heads}", wifi.heads.isEmpty())

                call(client, "https://kitchen.example/remote/companion")
                assertTrue("${wifi.heads}", wifi.heads.isNotEmpty() && wifi.heads.all { it.startsWith("CONNECT kitchen.example:443") })
                assertFalse(wifi.heads.any { "secret-token" in it })
            }
        }
    }

    /** Java's own sockets would ask this selector for a SOCKS proxy, behind OkHttp's back. */
    @Test fun aSocksProxyOfThePhoneIsNotUsedEither() {
        Listener("200 OK").use { portal ->
            Listener("200 OK").use { socks ->
                val before = ProxySelector.getDefault()
                ProxySelector.setDefault(Always(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", socks.port))))
                try {
                    val client = OkHttpClient.Builder().callTimeout(10, TimeUnit.SECONDS).forPortals().build()
                    assertEquals(200, call(client, "http://127.0.0.1:${portal.port}/remote/companion"))
                } finally { ProxySelector.setDefault(before) }
                assertEquals(1, portal.heads.size)
                assertTrue(socks.heads.isEmpty())
            }
        }
    }

    @Test fun updatesFromGitHubStillUseThePhonesProxy() {
        val before = ProxySelector.getDefault()
        val phone = Always(proxy)
        ProxySelector.setDefault(phone)
        try { assertSame(phone, OtaHttp.defaultClient().proxySelector) } finally { ProxySelector.setDefault(before) }
    }

    /** The source is all there is to ask: a new client that forgets this setting would show in no other test. */
    @Test fun everyClientInTheAppIsForPortalsOrOnlyForTheInternet() {
        // The last one asks for the proof and carries no token.
        val internet = setOf("PhotosPickerClient.kt", "MusicOEmbed.kt", "OtaHttp.kt", "PortalAddressProof.kt")
        val clients = File("src/main/java").walkTopDown().filter { it.extension == "kt" && "OkHttpClient.Builder()" in it.readText() }.toList()
        assertTrue("found ${clients.size}", clients.size >= 6)
        for (file in clients) assertEquals(file.name, file.name !in internet, ".forPortals()" in file.readText())
    }
}
