/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.companion

import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.security.MessageDigest
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import javax.net.SocketFactory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONObject

/** The pairing's token was kept back: nobody proved to be its Portal. To every feature the Portal is simply away. */
class PortalUnprovenException(message: String) : IOException(message)

/**
 * Every request with a pairing's token passes here ([PortalAddress.forPortals]). The token travels in clear text, so whoever has the
 * Portal's address in a hotel or an office could read it. That is why the one who answers must first prove to know the token
 * ([PortalAddressProof]), on the network the request will use, and again after a change of network, a failed request and [PROOF_LIFE_MS].
 *
 * - App closed: no proof, no token.
 * - App open: a Portal that has proved itself once always has to. One that never could (Hearthpane before 1.424), and an address that can't be
 *   asked (a name, a public one, IPv6), is used only on the network where it was paired. One paired before this rule came, and never
 *   proven, is used as before until its first proof.
 * - Otherwise nothing is sent, and the person is told once ([questions]): pair again, with the code on the Portal's own screen, or not now.
 *   Nobody can wave a token through: a wrong tap away from home could not be undone.
 *
 * What this does not stop: somebody in between on the same network who passes the proof on and then reads the request. That ends only when
 * requests are signed instead of carrying the token, or with TLS.
 */
class PortalGate(private val phone: Phone, private val memory: Memory, private val now: () -> Long,
    private val ask: (Link, host: String, port: Int, token: String) -> AddressAnswer = ::askOverHttp) {

    interface Phone {
        /** The network requests go over now, null without one. */
        fun link(): Link?
        /** The app is open, or a call goes on. */
        val inUse: Boolean
    }

    /** [id] is another one after each change, also of this phone's own address. [bind] ties a new socket to it. */
    class Link(val id: String, val bind: (Socket) -> Unit)

    /** Which pairings have been proven once, and where the others were made; by [keyOf]. */
    interface Memory {
        fun contains(key: String): Boolean
        fun add(key: String)
        /** Null only for a pairing from before 1.8.30; a later one always has a place, [NOWHERE] when it isn't known. */
        fun pairedAt(key: String): String?
        fun setPairedAt(key: String, place: String)
    }

    enum class Reason {
        /** It could prove itself before. */
        NOT_PROVEN,
        /** It never could, and this isn't the network where it was paired. */
        NEEDS_UPDATE,
        /** Nobody can be asked for a proof at an address of this kind. */
        ADDRESS,
    }

    /** Tell the person that nothing is sent to [key]'s Portal at [host] on network [link]. */
    data class Question(val key: String, val host: String, val port: Int, val link: String, val reason: Reason)

    private data class Place(val link: String, val host: String, val port: Int, val key: String) {
        val where get() = where(link, host, port)
    }

    /** What is known about one place; guarded by itself, except for what the person says: that must not wait for a Portal. */
    private class Entry {
        var answer: AddressAnswer? = null
        var atMs = 0L
        var refusedSinceMs = 0L
        var refusedLastMs: Long? = null
        @Volatile var silences = 0
        @Volatile var declined = false
        /** Ask again before the next request, however fresh the last refusal is. */
        @Volatile var askNow = false
    }

    private val entries = ConcurrentHashMap<Place, Entry>()
    private val mutableQuestions = MutableStateFlow<List<Question>>(emptyList())
    private val mutableUnable = MutableStateFlow<Set<String>>(emptySet())
    val questions: StateFlow<List<Question>> = mutableQuestions.asStateFlow()
    /** Pairings whose Portal never proved itself and can't: an older Hearthpane, of no use to a closed app. */
    val unable: StateFlow<Set<String>> = mutableUnable.asStateFlow()

    /** Whether [token]'s Portal has ever proved itself: only then it can be used while the app is closed. */
    fun hasProven(token: String): Boolean = memory.contains(keyOf(token))

    /** The person has read it, whatever they do next. */
    fun dismiss(question: Question) {
        entries[question.run { Place(link, host, port, key) }]?.declined = true
        mutableQuestions.update { it - question }
    }

    /** The network before a Portal is paired, for [paired]. */
    fun here(): String? = phone.link()?.id

    /** [token] was just handed out at [endpoint], for the code on the Portal's screen. [before]: [here] when it was asked for. */
    fun paired(token: String, endpoint: String, before: String?) {
        val url = endpoint.toHttpUrlOrNull()
        val known = url != null && before != null && before == here()
        memory.setPairedAt(keyOf(token), if (known) where(before!!, url!!.host, url.port) else NOWHERE)
    }

    /**
     * Opened anew: a Portal that was updated meanwhile proves itself before the first request, and a "Not now" from before doesn't keep
     * one away without a word.
     */
    fun appOpened() = entries.values.forEach {
        it.askNow = true
        it.declined = false
    }

    /** Returns when the token may be sent to [host] over [link], else throws. */
    internal fun check(link: Link, host: String, port: Int, token: String) {
        forgetOtherNetworks(link.id)
        val place = Place(link.id, host, port, keyOf(token))
        val entry = entries.getOrPut(place) { Entry() }
        if (PortalAddress.lan("http://$host:$port") == null) return uncheckable(place, entry, memory.contains(place.key))
        val silences = entry.silences
        // One question at a time: the others wait here and use its answer, also when there was none.
        synchronized(entry) {
            if (entry.silences != silences) throw PortalUnprovenException(SILENT)
            // Only now: the one before may just have been proven.
            val known = memory.contains(place.key)
            val age = now() - entry.atMs
            if (entry.answer == AddressAnswer.PROVEN && age < PROOF_LIFE_MS) return
            if (entry.answer != AddressAnswer.REFUSED || entry.askNow || age >= askAgainMs(known)) {
                entry.askNow = false
                entry.answer = ask(link, host, port, token)
                entry.atMs = now()
            }
            when (entry.answer) {
                AddressAnswer.PROVEN -> proven(place, entry)
                AddressAnswer.REFUSED -> refused(place, entry, known)
                else -> { entry.answer = null; entry.silences++; throw PortalUnprovenException(SILENT) }
            }
        }
    }

    private fun proven(place: Place, entry: Entry) {
        memory.add(place.key)
        entry.refusedLastMs = null
        mutableUnable.update { it - place.key }
        mutableQuestions.update { list -> list.filterNot { it.key == place.key } }
    }

    private fun refused(place: Place, entry: Entry, known: Boolean) {
        val last = entry.refusedLastMs
        if (last == null || now() - last > NEW_TROUBLE_MS) entry.refusedSinceMs = now()
        entry.refusedLastMs = now()
        if (!known) mutableUnable.update { it + place.key }
        val pairedAt = memory.pairedAt(place.key)
        if (phone.inUse && !known && (pairedAt == null || pairedAt == place.where)) return
        // One wrong answer isn't worth a question: a Portal that moves or restarts is found or back by then.
        if (now() - entry.refusedSinceMs >= ASK_PERSON_AFTER_MS) tell(place, entry, if (known) Reason.NOT_PROVEN else Reason.NEEDS_UPDATE)
        throw PortalUnprovenException("The Portal didn't prove that it is yours.")
    }

    private fun uncheckable(place: Place, entry: Entry, known: Boolean) {
        if (phone.inUse && !known && memory.pairedAt(place.key) == place.where) return
        tell(place, entry, Reason.ADDRESS)
        throw PortalUnprovenException("This kind of address can't be checked.")
    }

    private fun tell(place: Place, entry: Entry, reason: Reason) {
        if (!phone.inUse || entry.declined) return
        val question = Question(place.key, place.host, place.port, place.link, reason)
        mutableQuestions.update { if (question in it) it else it + question }
    }

    private fun askAgainMs(known: Boolean): Long = if (known) ASK_AGAIN_MS else ASK_UNABLE_AGAIN_MS

    /** A failed request: whoever answers there next has to prove itself. */
    internal fun failed(link: String, host: String, port: Int, token: String) {
        entries[Place(link, host, port, keyOf(token))]?.let { synchronized(it) { it.answer = null } }
    }

    private fun forgetOtherNetworks(link: String) {
        if (entries.keys.none { it.link != link }) return
        entries.keys.removeIf { it.link != link }
        mutableQuestions.update { list -> list.filter { it.link == link } }
    }

    // --- OkHttp ------------------------------------------------------------------------------

    private class Pass(val link: String)
    private val linkOfSocket = WeakHashMap<Socket, String>()

    /** Before a connection is chosen: proves, and remembers for which network. */
    internal val beforeConnecting = Interceptor { chain ->
        val request = chain.request()
        val token = tokenInClear(request) ?: return@Interceptor chain.proceed(request)
        val link = phone.link() ?: throw PortalUnprovenException("This phone has no network.")
        check(link, request.url.host, request.url.port, token)
        try { chain.proceed(request.newBuilder().tag(Pass::class.java, Pass(link.id)).build()) }
        catch (error: IOException) {
            // Also when it was cancelled: that is how a call ends whose time is over.
            failed(link.id, request.url.host, request.url.port, token)
            throw error
        }
    }

    /** On the connection, before the first byte: it has to be one over the proven network, also when it was kept from earlier. */
    internal val beforeSending = Interceptor { chain ->
        val request = chain.request()
        if (tokenInClear(request) != null) {
            val socket = checkNotNull(chain.connection()).socket()
            val over = synchronized(linkOfSocket) { linkOfSocket[socket] }
            if (over == null || over != request.tag(Pass::class.java)?.link) {
                socket.close()
                throw PortalUnprovenException("The network changed.")
            }
        }
        chain.proceed(request)
    }

    /** Sockets of the network in use at that moment. */
    internal val sockets: SocketFactory = DirectSockets(::prepare)

    /** Without a network only the phone itself can be reached. */
    internal fun prepare(socket: Socket) {
        val link = phone.link() ?: return
        link.bind(socket)
        synchronized(linkOfSocket) { linkOfSocket[socket] = link.id }
    }

    companion object {
        /** A proof is asked for again after this long, whatever happened. */
        const val PROOF_LIFE_MS = 10 * 60_000L
        private const val ASK_AGAIN_MS = 5_000L
        /** An older Hearthpane learns it with its next update, not within seconds. */
        private const val ASK_UNABLE_AGAIN_MS = 5 * 60_000L
        private const val ASK_PERSON_AFTER_MS = 15_000L
        /** After a pause this long a refusal is the first of a new trouble. */
        private const val NEW_TROUBLE_MS = 60_000L
        private const val SILENT = "The Portal didn't answer."
        private const val KEY_CHARS = 32
        /** No network is called so. */
        const val NOWHERE = ""
        private const val BEARER = "Bearer "
        private val THIS_PHONE = setOf("127.0.0.1", "::1")

        /** Names a pairing without telling its token. */
        fun keyOf(token: String): String = MessageDigest.getInstance("SHA-256").digest("portal-gate|$token".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }.take(KEY_CHARS)

        private fun where(link: String, host: String, port: Int) = "$link|$host:$port"

        /** Null when nobody on the way could read it: none, https, or an address inside this phone. */
        private fun tokenInClear(request: Request): String? =
            if (request.isHttps || request.url.host in THIS_PHONE) null
            else request.headers("Authorization").firstOrNull { it.startsWith(BEARER) }?.removePrefix(BEARER)

        @Volatile private var installed: PortalGate? = null
        /** Until [install] there is no network here, so nothing with a token gets out. */
        private val closed = PortalGate(object : Phone {
            override fun link(): Link? = null
            override val inUse = false
        }, object : Memory {
            override fun contains(key: String) = true
            override fun add(key: String) = Unit
            override fun pairedAt(key: String): String? = null
            override fun setPairedAt(key: String, place: String) = Unit
        }, { 0L })
        val shared: PortalGate get() = installed ?: closed
        fun install(gate: PortalGate) { installed = gate }
    }
}

/** A plain Java socket may ask the phone for a SOCKS proxy on its own; these don't. [prepare] runs before they connect. */
internal class DirectSockets(private val prepare: (Socket) -> Unit) : SocketFactory() {
    override fun createSocket(): Socket = Socket(Proxy.NO_PROXY).also { socket ->
        try { prepare(socket) } catch (error: Exception) { socket.close(); throw IOException("Could not use this network.", error) }
    }
    override fun createSocket(host: String?, port: Int): Socket =
        createSocket().apply { connect(InetSocketAddress(host, port)) }
    override fun createSocket(host: InetAddress?, port: Int): Socket =
        createSocket().apply { connect(InetSocketAddress(host, port)) }
    override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
        createSocket().apply { bind(InetSocketAddress(localHost, localPort)); connect(InetSocketAddress(host, port)) }
    override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
        createSocket().apply { bind(InetSocketAddress(localAddress, localPort)); connect(InetSocketAddress(address, port)) }
}

/** The question of [PortalAddressProof] over exactly this [link]. Whoever knows the token is its Portal, so any id it names will do. */
internal fun askOverHttp(link: PortalGate.Link, host: String, port: Int, token: String): AddressAnswer {
    val address = PortalAddress.lan("http://$host:$port") ?: return AddressAnswer.REFUSED
    val nonce = PortalAddressProof.newNonce()
    val request = PortalAddressProof.request(address, token, nonce)
    return try {
        PortalAddressProof.client.newBuilder().socketFactory(DirectSockets(link.bind)).build().newCall(request).execute().use { response: Response ->
            val source = response.body?.source() ?: return AddressAnswer.REFUSED
            if (source.request(PortalAddressProof.MAX_ANSWER_BYTES + 1)) return AddressAnswer.REFUSED
            val answer = runCatching { JSONObject(source.readUtf8()) }.getOrNull()
            val id = answer?.opt("id") as? String
            if (response.code == 200 && answer != null && id != null && PortalAddressProof.isRight(answer, token, nonce, address.host, address.port, id)) AddressAnswer.PROVEN
            else AddressAnswer.REFUSED
        }
    } catch (_: IOException) { AddressAnswer.SILENT }
}
