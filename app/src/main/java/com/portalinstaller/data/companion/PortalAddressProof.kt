/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.companion

import java.net.UnknownHostException
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import okhttp3.Dns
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

    private fun key(token: String): ByteArray = hmac(token.toByteArray(Charsets.UTF_8), LABEL)

    private fun hmac(key: ByteArray, text: String): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(text.toByteArray(Charsets.UTF_8))

    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
}

/** Addresses the app finds and gives up by itself. Anything else (https, a name, a path) was typed in by a person. */
internal object PortalAddress {
    private const val UNKNOWN_HOST = "unknown.invalid"
    /** Saved for a Portal whose old address is another one's now. Nothing can be sent there, see [GuardedDns]. */
    const val UNKNOWN = "http://$UNKNOWN_HOST:${CompanionEndpoint.DEFAULT_PORT}"
    private val IPV4 = Regex("""(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})""")

    data class Lan(val host: String, val port: Int)

    /** Host and port of `http://<private IPv4>:<port>`; null for every other address. */
    fun lan(endpoint: String): Lan? {
        val url = endpoint.toHttpUrlOrNull() ?: return null
        if (url.scheme != "http" || url.encodedPath != "/" || url.query != null) return null
        val parts = IPV4.matchEntire(url.host)?.groupValues?.drop(1)?.map { it.toInt() } ?: return null
        val private = parts[0] == 10 || parts[0] == 172 && parts[1] in 16..31 || parts[0] == 192 && parts[1] == 168
        return if (private && parts.all { it <= 255 }) Lan(url.host, url.port) else null
    }

    /** For the person; null while it isn't known. */
    fun shown(endpoint: String): String? = endpoint.takeIf { it != UNKNOWN }

    /** For every client that sends a pairing's token: the given-up address never reaches a name server. */
    object GuardedDns : Dns {
        override fun lookup(hostname: String) =
            if (hostname == UNKNOWN_HOST) throw UnknownHostException("This Portal's address isn't known.")
            else Dns.SYSTEM.lookup(hostname)
    }
}
