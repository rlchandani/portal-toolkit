/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.companion

import com.portalinstaller.data.companion.PortalAddress.forPortals
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** A pairing's token leaves the phone only for a Portal that has proved itself on this network. */
class PortalGateTest {
    private val token = "secret-token"
    private val host = "192.168.1.20"
    @Volatile private var time = 1_000_000L
    private var network = "home"
    private var open = false
    private val proven = mutableSetOf<String>()
    private val pairedAt = mutableMapOf<String, String>()
    private var answer = AddressAnswer.PROVEN
    private val asked = CopyOnWriteArrayList<String>()

    private val phone = object : PortalGate.Phone {
        override fun link() = if (network.isEmpty()) null else PortalGate.Link(network) {}
        override val inUse get() = open
    }
    private val memory = object : PortalGate.Memory {
        override fun contains(key: String) = synchronized(proven) { key in proven }
        override fun add(key: String) { synchronized(proven) { proven += key } }
        override fun pairedAt(key: String) = pairedAt[key]
        override fun setPairedAt(key: String, place: String) { pairedAt[key] = place }
    }
    private val gate = PortalGate(phone, memory, { time }) { link, host, port, _ -> asked += "${link.id} $host:$port"; answer }

    private fun passes(): Boolean = try { gate.check(phone.link()!!, host, 8723, token); true } catch (_: PortalUnprovenException) { false }

    @Test fun aPortalThatProvesItselfIsAskedOnceForEachNetwork() {
        assertTrue(passes() && passes())
        assertEquals(1, asked.size)
        network = "office"
        answer = AddressAnswer.REFUSED
        assertFalse("a stranger at the same address", passes())
        network = "home"
        answer = AddressAnswer.PROVEN
        assertTrue(passes())
        assertEquals("back home it has to prove itself again", listOf("home $host:8723", "office $host:8723", "home $host:8723"), asked)
    }

    @Test fun theProofIsAskedForAgainAfterAFailureAndAfterAWhile() {
        passes()
        gate.failed("home", host, 8723, token)
        passes()
        assertEquals(2, asked.size)
        time += PortalGate.PROOF_LIFE_MS
        passes()
        assertEquals(3, asked.size)
    }

    @Test fun withTheAppClosedThereIsNoTokenWithoutAProof() {
        answer = AddressAnswer.REFUSED
        assertFalse("an older Hearthpane", passes())
        assertTrue("nobody is asked behind a closed app", gate.questions.value.isEmpty())
        assertEquals(setOf(PortalGate.keyOf(token)), gate.unable.value)
        answer = AddressAnswer.SILENT
        time += 600_000
        assertFalse(passes())
    }

    @Test fun anOlderPortalIsUsedOnlyWhileTheAppIsOpen() {
        answer = AddressAnswer.REFUSED
        open = true
        assertTrue(passes())
        open = false
        assertFalse(passes())
        assertEquals("known for a while, not asked for each request", 1, asked.size)
        answer = AddressAnswer.PROVEN
        time += 300_000
        assertTrue("updated meanwhile", passes())
        assertTrue(gate.unable.value.isEmpty())
    }

    /** A pairing from before the gate, with a Hearthpane before 1.424. */
    @Test fun anOldPairingThatWasNeverProvenSendsNothingBehindAClosedAppOnAnyNetwork() {
        answer = AddressAnswer.REFUSED
        for (name in listOf("home", "office", "hotel", "home")) {
            network = name
            open = true
            assertTrue("$name, app open: as before", passes())
            open = false
            assertFalse("$name, just closed", passes())
            time += 600_000
            assertFalse("$name, closed for long", passes())
        }
        Server(proves = null).use { portal ->
            assertThrows(PortalUnprovenException::class.java) { client(real(asks(portal))).get(portal) }
            assertEquals(0, portal.tokens())
        }
    }

    @Test fun anOpenedAppAsksForTheProofBeforeTheFirstRequest() {
        answer = AddressAnswer.REFUSED
        open = true
        assertTrue(passes())
        open = false
        answer = AddressAnswer.PROVEN
        open = true
        gate.appOpened()
        assertTrue(passes())
        assertEquals("updated a moment ago, and asked at once", 2, asked.size)
        assertTrue(PortalGate.keyOf(token) in proven)
        Server(proves = token).use { portal ->
            client(real(asks(portal))).get(portal)
            assertEquals("the proof comes before the token", listOf(true, false), portal.heads.map { "/remote/whereis" in it })
        }
    }

    @Test fun whoProvedItselfOnceAlwaysHasToAndThePersonIsAsked() {
        passes()
        gate.failed("home", host, 8723, token)
        answer = AddressAnswer.REFUSED
        open = true
        assertFalse(passes())
        assertTrue("first the search for a moved Portal has its turn", gate.questions.value.isEmpty())
        time += 15_000
        assertFalse(passes())
        val question = gate.questions.value.single()
        assertEquals(PortalGate.Reason.NOT_PROVEN, question.reason)
        gate.dismiss(question)
        assertTrue(gate.questions.value.isEmpty())
        assertFalse("nobody can wave it through", passes())
        network = "office"
        assertFalse(passes())
        time += 15_000
        assertFalse(passes())
        assertEquals("another network, told once more", 1, gate.questions.value.size)
    }

    @Test fun aNoIsNotAskedAgainOnThisNetwork() {
        passes()
        gate.failed("home", host, 8723, token)
        answer = AddressAnswer.REFUSED
        open = true
        passes()
        time += 15_000
        passes()
        gate.dismiss(gate.questions.value.single())
        time += 60_000
        assertFalse(passes())
        assertTrue(gate.questions.value.isEmpty())
    }

    @Test fun aQuestionGoesAwayWithTheProofAndWithTheNetwork() {
        fun raise() {
            answer = AddressAnswer.PROVEN; gate.failed(network, host, 8723, token); passes()
            answer = AddressAnswer.REFUSED; gate.failed(network, host, 8723, token); passes()
            time += 15_000; passes()
            assertEquals(1, gate.questions.value.size)
        }
        open = true
        raise()
        answer = AddressAnswer.PROVEN
        time += 5_000
        assertTrue(passes() && gate.questions.value.isEmpty())
        raise()
        network = "office"
        answer = AddressAnswer.PROVEN
        assertTrue(passes() && gate.questions.value.isEmpty())
    }

    @Test fun anAddressThatCannotBeCheckedWorksOnlyWhereItWasPaired() {
        open = true
        for (host in listOf("portal.local", "kitchen", "8.8.8.8", "100.64.0.7", "172.32.0.1", "fd00::5")) {
            network = "home"
            pairedAt.clear()
            fun goes() = try { gate.check(phone.link()!!, host, 8723, token); true } catch (_: PortalUnprovenException) { false }
            assertFalse("$host, paired who knows where", goes())
            assertEquals(host, PortalGate.Reason.ADDRESS, gate.questions.value.single().reason)
            gate.dismiss(gate.questions.value.single())
            gate.paired(token, if (':' in host) "http://[$host]:8723" else "http://$host:8723", before = "home")
            assertTrue(host, goes())
            open = false
            assertFalse("$host, app closed", goes())
            open = true
            network = "hotel"
            assertFalse("$host elsewhere", goes())
            gate.dismiss(gate.questions.value.single())
        }
        assertTrue("nobody there is asked for a proof", asked.isEmpty())
        assertTrue("and an update would not help", gate.unable.value.isEmpty())
    }

    /** As after the way back to 1.424.1: the old pairing is over, and the new one is with a Portal that can't prove itself. */
    @Test fun aNewPairingWithAnOlderPortalStaysOnItsNetwork() {
        open = true
        passes()
        gate.failed("home", host, 8723, token)
        answer = AddressAnswer.REFUSED
        assertFalse("the old token", passes())
        val new = "new-token"
        fun goes() = try { gate.check(phone.link()!!, host, 8723, new); true } catch (_: PortalUnprovenException) { false }
        gate.paired(new, "http://$host:8723", before = gate.here())
        assertTrue(goes())
        open = false
        assertFalse("never behind a closed app", goes())
        open = true
        network = "hotel"
        assertFalse(goes())
        time += 15_000
        assertFalse(goes())
        time += 300_000
        goes(); time += 15_000; goes()
        assertEquals(PortalGate.Reason.NEEDS_UPDATE, gate.questions.value.single().reason)
        // Android gives the same Wi-Fi a new number each time.
        network = "home-2"
        assertFalse("at home again, but nobody can tell", goes())
        time += 300_000
        answer = AddressAnswer.PROVEN
        assertTrue("updated", goes())
        gate.failed("home-2", host, 8723, new)
        answer = AddressAnswer.REFUSED
        assertFalse("from then on always", goes())
    }

    @Test fun aNetworkThatChangedWhilePairingIsNotRemembered() {
        open = true
        answer = AddressAnswer.REFUSED
        for ((endpoint, before) in listOf("http://$host:8723" to "home", "http://$host:8723" to null, "no address" to "office")) {
            network = "office"
            pairedAt.clear()
            gate.paired(token, endpoint, before)
            for (name in listOf("office", "home", "hotel")) {
                network = name
                assertFalse("$endpoint, paired on $before: not the open rule of old pairings", passes())
            }
        }
    }

    /** One request proves the Portal, that proof ends, a stranger answers: who waited all the time must not pass as "never proven". */
    @Test fun whoWaitedLearnsThatThePortalHasProvedItself() {
        open = true
        val asking = java.util.concurrent.CountDownLatch(1)
        val answerNow = java.util.concurrent.CountDownLatch(1)
        val asks = java.util.concurrent.atomic.AtomicInteger()
        // The first proof is over at the moment it is saved, so the one who waits has to ask for itself.
        val forgetful = object : PortalGate.Memory by memory {
            override fun add(key: String) { memory.add(key); time += PortalGate.PROOF_LIFE_MS }
        }
        val gate = PortalGate(phone, forgetful, { time }) { _, _, _, _ ->
            if (asks.incrementAndGet() > 1) AddressAnswer.REFUSED
            else { asking.countDown(); answerNow.await(5, TimeUnit.SECONDS); AddressAnswer.PROVEN }
        }
        val link = phone.link()!!
        val first = thread(isDaemon = true) { gate.check(link, host, 8723, token) }
        assertTrue(asking.await(5, TimeUnit.SECONDS))
        val passed = java.util.concurrent.atomic.AtomicReference<Boolean>()
        val second = thread(isDaemon = true) { passed.set(try { gate.check(link, host, 8723, token); true } catch (_: PortalUnprovenException) { false }) }
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (second.state != Thread.State.BLOCKED && System.nanoTime() < until) Thread.sleep(2)
        answerNow.countDown()
        first.join(5_000)
        second.join(5_000)
        assertEquals(2, asks.get())
        assertEquals(false, passed.get())
    }

    @Test fun onePortalThatFailsDoesNotStopTheOther() {
        val both = PortalGate(phone, memory, { time }) { _, _, _, token -> if (token == "den") AddressAnswer.PROVEN else AddressAnswer.REFUSED }
        proven += listOf(PortalGate.keyOf("kitchen"), PortalGate.keyOf("den"))
        open = true
        both.check(phone.link()!!, "192.168.1.21", 8723, "den")
        assertThrows(PortalUnprovenException::class.java) { both.check(phone.link()!!, host, 8723, "kitchen") }
        time += 15_000
        assertThrows(PortalUnprovenException::class.java) { both.check(phone.link()!!, host, 8723, "kitchen") }
        both.check(phone.link()!!, "192.168.1.21", 8723, "den")
        assertEquals(listOf(PortalGate.keyOf("kitchen")), both.questions.value.map { it.key })
    }

    @Test fun aNoCountsUntilTheAppIsOpenedAgain() {
        proven += PortalGate.keyOf(token)
        answer = AddressAnswer.REFUSED
        open = true
        passes()
        time += 15_000
        passes()
        gate.dismiss(gate.questions.value.single())
        time += 5_000
        passes()
        assertTrue(gate.questions.value.isEmpty())
        gate.appOpened()
        time += 5_000
        passes()
        assertEquals(1, gate.questions.value.size)
        assertTrue("it could before, so it needs no update", gate.unable.value.isEmpty())
    }

    @Test fun aNewTroubleGivesTheSearchItsTimeAgain() {
        proven += PortalGate.keyOf(token)
        answer = AddressAnswer.REFUSED
        open = true
        passes()
        time += 120_000
        passes()
        assertTrue(gate.questions.value.isEmpty())
        time += 15_000
        passes()
        assertEquals(1, gate.questions.value.size)
    }

    @Test fun whoWaitedForASilentPortalDoesNotAskAgain() {
        val asking = java.util.concurrent.CountDownLatch(1)
        val answerNow = java.util.concurrent.CountDownLatch(1)
        val asks = java.util.concurrent.atomic.AtomicInteger()
        val gate = PortalGate(phone, memory, { time }) { _, _, _, _ -> asks.incrementAndGet(); asking.countDown(); answerNow.await(5, TimeUnit.SECONDS); AddressAnswer.SILENT }
        val link = phone.link()!!
        val failed = java.util.concurrent.atomic.AtomicInteger()
        fun request() = thread(isDaemon = true) { try { gate.check(link, host, 8723, token) } catch (_: PortalUnprovenException) { failed.incrementAndGet() } }
        val first = request()
        assertTrue(asking.await(5, TimeUnit.SECONDS))
        val others = List(4) { request() }
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (others.any { it.state != Thread.State.BLOCKED } && System.nanoTime() < until) Thread.sleep(2)
        answerNow.countDown()
        (others + first).forEach { it.join(5_000) }
        assertEquals(5, failed.get())
        assertEquals(1, asks.get())
    }

    // --- with real connections -------------------------------------------------------------------

    /** Stands at [host]: keeps every request's head. [proves] with this token, or not at all. */
    private inner class Server(@Volatile var proves: String?) : Closeable {
        private val server = ServerSocket(0, 20, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        val heads = CopyOnWriteArrayList<String>()
        val bodies = CopyOnWriteArrayList<String>()
        /** Takes requests and says nothing. */
        @Volatile var mute = false
        init { thread(isDaemon = true) { while (true) { val s = try { server.accept() } catch (_: IOException) { return@thread }; thread(isDaemon = true) { serve(s) } } } }

        private fun serve(socket: Socket) = try {
            socket.use {
                it.soTimeout = 5_000
                val input = it.getInputStream()
                while (true) {
                    val head = StringBuilder()
                    while (!head.endsWith("\r\n\r\n")) { val c = input.read(); if (c < 0) return@use; head.append(c.toChar()) }
                    heads += head.toString()
                    val length = Regex("(?i)content-length: (\\d+)").find(head)?.groupValues?.get(1)?.toInt() ?: 0
                    val body = String(ByteArray(length).also { bytes -> var n = 0; while (n < length) n += input.read(bytes, n, length - n) })
                    if (body.isNotEmpty()) bodies += body
                    if (mute) { while (input.read() >= 0) Unit; return@use }
                    val text = if ("/remote/whereis" in head) prove(body) else "{}"
                    val status = if (text == null) "404 Not Found" else "200 OK"
                    it.getOutputStream().write("HTTP/1.1 $status\r\nContent-Length: ${(text ?: "{}").length}\r\n\r\n${text ?: "{}"}".toByteArray())
                }
            }
        } catch (_: IOException) { /* the client went away; the test looks at what arrived */ }

        private fun prove(body: String): String? {
            val key = proves ?: return null
            val nonce = Regex("\"n\":\"([0-9a-f]+)\"").find(body)!!.groupValues[1]
            return """{"ok":true,"id":"kitchen","here":"${PortalAddressProof.here(key, nonce, host, port, "kitchen")}"}"""
        }
        fun tokens() = heads.count { token in it }
        override fun close() = server.close()
    }

    @Test fun aRequestThatNobodyAnswersEndsTheProof() {
        Server(proves = token).use { portal ->
            var questions = 0
            val question = asks(portal)
            val client = client(real { link, host, port, token -> questions++; question(link, host, port, token) })
            client.get(portal)
            assertEquals(1, questions)
            portal.mute = true
            assertThrows(IOException::class.java) { client.newBuilder().callTimeout(500, TimeUnit.MILLISECONDS).build().get(portal) }
            portal.mute = false
            client.get(portal)
            assertEquals(2, questions)
        }
    }

    /** Connections to [host] end at this computer, for the gate's question too. */
    private class ToHere : Socket() {
        override fun connect(endpoint: java.net.SocketAddress, timeout: Int) =
            super.connect(InetSocketAddress("127.0.0.1", (endpoint as InetSocketAddress).port), timeout)
    }

    private fun real(ask: (PortalGate.Link, String, Int, String) -> AddressAnswer) = PortalGate(phone, memory, { time }, ask)

    /** The real question, answered by [server] directly: only the way there is shortened. */
    private fun asks(server: Server): (PortalGate.Link, String, Int, String) -> AddressAnswer = { _, _, port, token ->
        val nonce = PortalAddressProof.newNonce()
        val request = PortalAddressProof.request(PortalAddress.Lan(host, port), token, nonce)
        PortalAddressProof.client.newBuilder().socketFactory(hereFactory {}).build().newCall(request).execute().use {
            val answer = org.json.JSONObject(it.body!!.string())
            if (it.code == 200 && PortalAddressProof.isRight(answer, token, nonce, host, port, "kitchen")) AddressAnswer.PROVEN else AddressAnswer.REFUSED
        }.also { assertEquals(server.port, port) }
    }

    private fun hereFactory(prepare: (Socket) -> Unit) = object : javax.net.SocketFactory() {
        override fun createSocket(): Socket = ToHere().also(prepare)
        override fun createSocket(host: String?, port: Int) = throw IOException("unused")
        override fun createSocket(host: InetAddress?, port: Int) = throw IOException("unused")
        override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int) = throw IOException("unused")
        override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int) = throw IOException("unused")
    }

    private fun client(gate: PortalGate): OkHttpClient = OkHttpClient.Builder().callTimeout(10, TimeUnit.SECONDS).retryOnConnectionFailure(false).forPortals(gate)
        .dns(Dns.SYSTEM).socketFactory(hereFactory(gate::prepare)).build()

    private fun OkHttpClient.get(server: Server): Int =
        newCall(Request.Builder().url("http://$host:${server.port}/remote/companion").header("Authorization", "Bearer $token").build()).execute().use { it.body!!.string(); it.code }

    @Test fun onlyThePortalThatKnowsTheTokenGetsIt() {
        Server(proves = token).use { portal ->
            val client = client(real(asks(portal)))
            assertEquals(200, client.get(portal))
            assertEquals(200, client.get(portal))
            assertEquals(2, portal.tokens())
            assertFalse("the question doesn't carry it", portal.heads.first { "whereis" in it }.contains(token))
        }
        for (stranger in listOf(null, "another-token")) Server(stranger).use { server ->
            assertThrows(PortalUnprovenException::class.java) { client(real(asks(server))).get(server) }
            assertEquals("$stranger", 0, server.tokens())
            assertEquals(1, server.heads.size)
            time += 60_000
            assertThrows(PortalUnprovenException::class.java) { client(real(asks(server))).get(server) }
            assertFalse("not in a body either", server.bodies.any { token in it })
            assertEquals("each question is good only once", 2, server.bodies.toSet().size)
        }
    }

    @Test fun aConnectionKeptFromAnotherNetworkIsNotUsed() {
        Server(proves = token).use { portal ->
            val client = client(real(asks(portal)))
            client.get(portal)
            network = "office"
            assertThrows(PortalUnprovenException::class.java) { client.get(portal) }
            assertEquals("nothing went over the old connection", 1, portal.tokens())
            assertEquals("a new one is fine", 200, client.get(portal))
        }
    }

    @Test fun aChangeOfNetworkWhileThePortalIsAskedStopsTheRequest() {
        Server(proves = token).use { portal ->
            val question = asks(portal)
            val client = client(real { link, host, port, token -> question(link, host, port, token).also { network = "office" } })
            assertThrows(PortalUnprovenException::class.java) { client.get(portal) }
            assertEquals(0, portal.tokens())
        }
    }

    @Test fun afterAFailedRequestTheProofIsAskedForAgain() {
        Server(proves = token).use { portal ->
            val client = client(real(asks(portal)))
            client.get(portal)
            portal.proves = null
            time += 1_000
            assertEquals("still proven", 200, client.get(portal))
            client.connectionPool.evictAll()
            portal.close()
            assertThrows(IOException::class.java) { client.get(portal) }
            assertThrows("nobody there: not even the question is answered", IOException::class.java) { client.get(portal) }
            assertEquals(2, portal.tokens())
        }
    }

    @Test fun withoutANetworkNothingLeavesAndBeforeTheStartNeither() {
        network = ""
        Server(proves = token).use { portal ->
            assertThrows(PortalUnprovenException::class.java) { client(real(asks(portal))).get(portal) }
            assertThrows(PortalUnprovenException::class.java) { client(PortalGate.shared).get(portal) }
            assertTrue(portal.heads.isEmpty())
        }
    }

    @Test fun aKeyDoesNotTellTheToken() {
        assertEquals(PortalGate.keyOf(token), PortalGate.keyOf(token))
        assertFalse(token in PortalGate.keyOf(token))
        assertFalse(PortalGate.keyOf("other") == PortalGate.keyOf(token))
    }
}
