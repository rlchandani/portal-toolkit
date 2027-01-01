/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.companion

import java.io.IOException
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.net.UnknownHostException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

/** What an address answers when it is asked whether it is a certain paired Portal. */
enum class AddressAnswer {
    PROVEN,
    /** Something is there, but it doesn't prove to be that Portal (also an older Hearthpane). */
    REFUSED,
    SILENT,
}

/**
 * How this phone and a Portal recognise each other at a new address: both prove that they know the pairing's token, and
 * neither sends it. The proofs name the address that is called; the Portal puts in its own, so a false Portal that passes
 * the question on gets no answer for itself. The Portal's half is `RemoteWhereis`; both are pinned by one known answer.
 */
internal object PortalAddressProof {
    const val ROUTE = "whereis"
    const val MAX_ANSWER_BYTES = 1_024L
    private const val LABEL = "hearthpane-where-v1"
    private const val NONCE_BYTES = 16
    private val random = SecureRandom()

    fun newNonce(): String = hex(ByteArray(NONCE_BYTES).also(random::nextBytes))

    /** Token as UTF-8, [host] as plain dotted IPv4, [port] in decimal. */
    fun ask(token: String, nonce: String, host: String, port: Int): String = hex(hmac(key(token), "ask|$nonce|$host|$port"))

    fun here(token: String, nonce: String, host: String, port: Int, id: String): String =
        hex(hmac(key(token), "here|$nonce|$host|$port|$id"))

    /** [id] is the saved one: an answer that names another Portal is no proof, however it was signed. */
    fun isRight(answer: JSONObject, token: String, nonce: String, host: String, port: Int, id: String): Boolean {
        val given = answer.opt("here") as? String ?: return false
        return answer.opt("id") == id &&
            MessageDigest.isEqual(given.toByteArray(Charsets.UTF_8), here(token, nonce, host, port, id).toByteArray(Charsets.UTF_8))
    }

    internal fun request(at: PortalAddress.Lan, token: String, nonce: String): Request = Request.Builder().url("http://${at.host}:${at.port}/remote/$ROUTE")
        .header("Accept", "application/json").header("Connection", "close")
        .post(JSONObject().put("n", nonce).put("ask", ask(token, nonce, at.host, at.port)).toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
        .build()

    /** Carries no token, so it is the one client that needs no proof. */
    internal val client: OkHttpClient by lazy {
        OkHttpClient.Builder().connectTimeout(ANSWER_MS, TimeUnit.MILLISECONDS).callTimeout(ANSWER_MS, TimeUnit.MILLISECONDS)
            .proxy(Proxy.NO_PROXY).followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()
    }
    private const val ANSWER_MS = 3_000L

    private fun key(token: String): ByteArray = hmac(token.toByteArray(Charsets.UTF_8), LABEL)

    private fun hmac(key: ByteArray, text: String): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(text.toByteArray(Charsets.UTF_8))

    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
}

/** Addresses the app finds and gives up by itself. Anything else (https, a name, a path) was typed in by a person. */
internal object PortalAddress {
    private const val UNKNOWN_HOST = "unknown.invalid"
    /** Saved for a Portal whose old address is another one's now. Nothing can be sent there, see [forPortals]. */
    const val UNKNOWN = "http://$UNKNOWN_HOST:${CompanionEndpoint.DEFAULT_PORT}"
    private val IPV4 = Regex("""(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})""")

    data class Lan(val host: String, val port: Int)

    /** Host and port of `http://<private IPv4>:<port>`; null for every other address. */
    fun lan(endpoint: String): Lan? {
        val url = endpoint.toHttpUrlOrNull() ?: return null
        if (url.scheme != "http" || url.encodedPath != "/" || url.query != null) return null
        return if (isPrivate(url.host)) Lan(url.host, url.port) else null
    }

    private fun isPrivate(host: String): Boolean {
        val parts = IPV4.matchEntire(host)?.groupValues?.drop(1)?.map { it.toInt() } ?: return false
        return parts.all { it <= 255 } &&
            (parts[0] == 10 || parts[0] == 172 && parts[1] in 16..31 || parts[0] == 192 && parts[1] == 168)
    }

    /** Every client that sends a pairing's token is built with this: [PortalGate] keeps it back until the Portal has proved itself. */
    fun OkHttpClient.Builder.forPortals(gate: PortalGate = PortalGate.shared, usualProxies: () -> ProxySelector? = ProxySelector::getDefault): OkHttpClient.Builder =
        dns(GuardedDns).proxySelector(NoProxyForHttp(usualProxies)).socketFactory(gate.sockets)
            .addInterceptor(gate.beforeConnecting).addNetworkInterceptor(gate.beforeSending)

    /** For the person; null while it isn't known. */
    fun shown(endpoint: String): String? = endpoint.takeIf { it != UNKNOWN }

    /** "192.168.1.20:8723", to compare with what the Portal shows beside its code. */
    fun short(endpoint: String): String = endpoint.removePrefix("http://")

    /** The given-up address never reaches a name server. */
    object GuardedDns : Dns {
        override fun lookup(hostname: String) =
            if (hostname == UNKNOWN_HOST) throw UnknownHostException("This Portal's address isn't known.")
            else Dns.SYSTEM.lookup(hostname)
    }

    /**
     * Plain http to a Portal never uses a proxy, whatever the Portal's address is called: the token is readable in it.
     * With https a proxy only passes on what it can't read, so there the phone's usual choice counts.
     */
    class NoProxyForHttp(private val usual: () -> ProxySelector? = ProxySelector::getDefault) : ProxySelector() {
        override fun select(uri: URI?): List<Proxy> =
            if (uri?.scheme.equals("https", ignoreCase = true)) usual()?.select(uri) ?: listOf(Proxy.NO_PROXY) else listOf(Proxy.NO_PROXY)

        override fun connectFailed(uri: URI?, address: SocketAddress?, error: IOException?) {
            usual()?.connectFailed(uri, address, error)
        }
    }
}
