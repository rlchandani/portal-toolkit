/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.calls

import android.app.Application
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.portalinstaller.data.calls.PhoneCallEffect as Fx
import com.portalinstaller.data.companion.CompanionClient
import com.portalinstaller.data.companion.FileCompanionSessionStore
import com.portalinstaller.data.companion.PortalGate
import com.portalinstaller.data.companion.PortalTroubleBoard
import com.portalinstaller.data.companion.PrefsHouseholdKeySource
import com.portalinstaller.data.dinner.DinnerRepository
import com.portalinstaller.ui.calls.PhoneCallActivity
import java.security.SecureRandom
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Phone ↔ Portal calls at runtime. Polls every paired Portal while Portal Toolkit is in the
 * foreground (and for as long as a call lasts), feeds the pure [PhoneCallMachine] and performs
 * its effects on the main thread. Calling 2b: with "Ring when Portal Toolkit is closed" on and the
 * phone on Wi-Fi, [CallStandbyService] keeps one long-poll parked at each Portal instead, so a
 * Portal can ring this phone with the app closed (see [CallStandbyPolicy]).
 */
object PhoneCalls : DefaultLifecycleObserver {
    private const val TAG = "ToolkitCalls"
    private const val TICK_MS = 500L
    private const val ID_BYTES = 8
    /** A Portal may hear our offer before the vouching `call_join` reached it: retry briefly. */
    private const val LEG_OFFER_TRIES = 5
    private const val LEG_RETRY_MS = 700L
    private const val HTTP_CONFLICT = 409

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val random = SecureRandom()
    private val mutableState = MutableStateFlow(PhoneCallState())
    val state: StateFlow<PhoneCallState> = mutableState.asStateFlow()
    private val mutableContacts = MutableStateFlow<List<CallContact>>(emptyList())
    val contacts: StateFlow<List<CallContact>> = mutableContacts.asStateFlow()
    private val mutableMedia = MutableStateFlow<PhoneCallMedia?>(null)
    val media: StateFlow<PhoneCallMedia?> = mutableMedia.asStateFlow()
    /** False when this phone has no household key yet (pair a Portal first). */
    private val mutableReady = MutableStateFlow(true)
    val ready: StateFlow<Boolean> = mutableReady.asStateFlow()
    private val mutableStandby = MutableStateFlow(CallStandbyPolicy.Mode.OFF)
    /** What background ringing is doing right now (the service sets it). */
    val standby: StateFlow<CallStandbyPolicy.Mode> = mutableStandby.asStateFlow()

    private lateinit var app: Application
    @Volatile private var foreground = false
    @Volatile private var callsPages = 0
    /** How often each Portal is asked now; null while only parked polls (or nothing) should run. */
    private val pace = MutableStateFlow<Long?>(null)
    private var pollJob: Job? = null
    private val pollJobs = HashMap<String, Job>()
    private var tickJob: Job? = null
    private val parkJobs = HashMap<String, Job>()
    @Volatile private var endpoints: Map<String, CallEndpoint> = emptyMap()
    private val http = OkHttpCallHttp()
    private val probe = CallTroubleProbe(CompanionClient())

    fun install(application: Application) {
        app = application
        ProcessLifecycleOwner.get().lifecycle.addObserver(this)
        PhoneMessages.install(application)
    }

    override fun onStart(owner: LifecycleOwner) { foreground = true; syncPace(); startPolling() }
    override fun onStop(owner: LifecycleOwner) { foreground = false; syncPace(); syncPolling() }
    val inForeground: Boolean get() = foreground

    /** The Calls page came or went (main thread): its presence and rings are as fresh as they get. */
    fun callsPageShown(shown: Boolean) {
        callsPages = (callsPages + if (shown) 1 else -1).coerceAtLeast(0)
        syncPace()
    }

    private fun syncPace() = synchronized(this) {
        pace.value = PhoneCallTimings.pollEveryMs(mutableState.value, foreground, callsPages > 0)
    }

    // --- user actions (main thread) --------------------------------------------------------

    fun dial(contact: CallContact, video: Boolean): Boolean {
        val ref = contact.ref() ?: return false
        if (state.value.call != null || !CallContacts.presence(contact, now()).callable) return false
        dispatch(PhoneCallEvent.Dial(newId(), ref, video, now()))
        return true
    }

    // Both name the ring they are meant for: one that comes late must not take, or turn away, the next call.
    fun answer(callId: String, audioOnly: Boolean) { if (state.value.rings(callId)) dispatch(PhoneCallEvent.Answer(audioOnly, now())) }
    fun decline(callId: String) { if (state.value.rings(callId)) dispatch(PhoneCallEvent.Decline(now())) }
    fun hangUp() = dispatch(PhoneCallEvent.HangUp(now()))
    fun toggleMic() = dispatch(PhoneCallEvent.ToggleMic)
    fun toggleCamera() = dispatch(PhoneCallEvent.ToggleCamera)
    fun toggleSpeaker() = dispatch(PhoneCallEvent.ToggleSpeaker)
    fun dismissEnded() = dispatch(PhoneCallEvent.DismissEnded)
    fun moveTo(contact: CallContact) { contact.ref()?.let { dispatch(PhoneCallEvent.MoveTo(it, now())) } }
    fun pullBack() = dispatch(PhoneCallEvent.PullBack(now()))

    /** Portals this call could move to now ("To Portal"): paired, available and not already in it. */
    fun moveTargets(call: PhoneCall): List<CallContact> = contacts.value.filter { c ->
        val ref = c.ref() ?: return@filter false
        CallContacts.presence(c, now()) == ContactPresence.AVAILABLE && PhoneGroupMachine.canMove(call, ref)
    }

    /** The paired Portal behind [PortalGate.keyOf], null for one that is no longer paired. */
    fun portalOf(key: String): CallContact? = endpoints.values.firstOrNull { PortalGate.keyOf(it.token) == key }
        ?.let { endpoint -> contacts.value.firstOrNull { it.sessionId == endpoint.sessionId } }

    /** The service: background ringing is [mode] now. */
    fun setStandby(mode: CallStandbyPolicy.Mode) {
        if (!::app.isInitialized) return
        mutableStandby.value = mode
        syncPolling()
    }

    // --- reducer + effects -----------------------------------------------------------------

    fun dispatch(event: PhoneCallEvent) {
        val step = synchronized(this) {
            PhoneCallMachine.reduce(mutableState.value, event).also { mutableState.value = it.state; syncPace() }
        }
        scope.launch {
            step.effects.forEach { e -> runCatching { perform(e) }.onFailure { Log.w(TAG, "effect ${e.javaClass.simpleName} failed", it) } }
            step.state.call?.let { c -> mutableMedia.value?.let { m -> m.groupSize(c.people) } }
            syncTimers()
        }
    }

    private fun perform(effect: Fx) {
        when (effect) {
            is Fx.SendRing -> send(effect.call.portal) { CallWire.ringBody(effect.call.id, it.portalId, effect.call.video, phoneName()) }
                .let { job -> scope.launch { val r = job.await(); dispatch(PhoneCallEvent.RingSent(effect.call.id, r?.reply, r?.quietEndMin, now())) } }
            is Fx.SendMoveRing -> sendMoveRing(effect)
            is Fx.SendReply -> send(effect.portal) { CallWire.replyBody(effect.callId, it.portalId, effect.reply) }
            is Fx.SendEnd -> send(effect.portal) { CallWire.endBody(effect.callId, it.portalId, effect.reason, effect.movedTo) }
            is Fx.SendMedia -> effect.call.members.forEach { p ->
                send(p) { CallWire.mediaBody(effect.call.id, it.portalId, effect.call.cameraOn, effect.call.micOn) }
            }
            is Fx.SendJoin -> send(effect.to) { CallWire.joinBody(effect.callId, it.portalId, effect.newcomer.portalId, effect.newcomer.name) }
            is Fx.SendMoved -> send(effect.to) { CallWire.movedBody(effect.callId, it.portalId) }
            is Fx.SendPull -> send(effect.to) { CallWire.pullBody(effect.callId, it.portalId) }
            is Fx.StartMedia -> startMedia(effect.call)
            is Fx.StartLeg -> mutableMedia.value?.let { m -> offer(effect.callId, effect.portal, m, LEG_OFFER_TRIES) }
            is Fx.ClosePeer -> mutableMedia.value?.close(effect.sessionId)
            Fx.StopMedia -> { mutableMedia.value?.release(); mutableMedia.value = null }
            is Fx.SetMic -> mutableMedia.value?.mic(effect.on)
            is Fx.SetCamera -> mutableMedia.value?.camera(effect.on)
            is Fx.SetSpeaker -> mutableMedia.value?.speaker(effect.on)
            is Fx.ShowIncoming -> { CallAlerts.incoming(app, effect.call); if (foreground) PhoneCallActivity.open(app) }
            Fx.StartRingtone -> CallAlerts.startRingtone(app)
            Fx.StopRingtone -> CallAlerts.stopRingtone()
            is Fx.NotifyMissed -> CallAlerts.missed(app, effect.ended)
            Fx.ClearIncoming -> CallAlerts.clearIncoming(app)
        }
    }

    private fun sendMoveRing(e: Fx.SendMoveRing) {
        val members = e.members.map { MemberRef(it.portalId, it.name) }
        val job = send(e.to) { CallWire.ringBody(e.call.id, it.portalId, e.call.video, phoneName(), members, move = true) }
        scope.launch { val r = job.await(); dispatch(PhoneCallEvent.MoveRingSent(e.call.id, e.to.sessionId, r?.reply, now())) }
    }

    private fun send(portal: PortalRef, body: (PortalRef) -> String) = scope.async {
        val endpoint = endpoints[portal.sessionId] ?: return@async null
        val client = client() ?: return@async null
        try { client.send(endpoint, body(portal)) } catch (e: CancellationException) { throw e } catch (e: Exception) {
            Log.w(TAG, "send failed: ${e.javaClass.simpleName}"); null
        }
    }

    private fun startMedia(call: PhoneCall) {
        mutableMedia.value?.release()
        val m = PhoneCallMedia(app, object : PhoneCallMedia.Events {
            override fun onConnected(peer: String) = dispatch(PhoneCallEvent.MediaUp(call.id, now(), peer))
            override fun onDisconnected(peer: String) = dispatch(PhoneCallEvent.MediaDown(call.id, now(), peer))
        })
        mutableMedia.value = m
        m.camera(call.cameraOn)
        m.mic(call.micOn)
        m.speaker(call.speakerOn)
        m.groupSize(call.people)
        offer(call.id, call.portal, m, tries = 1)
    }

    /** Offers to one Portal; a 409 means its vouching `call_join` hasn't arrived yet, so try again briefly. */
    private fun offer(callId: String, portal: PortalRef, m: PhoneCallMedia, tries: Int) {
        m.createOffer(portal.sessionId) { sdp -> scope.launch { exchange(callId, portal, m, sdp, tries) } }
    }

    private suspend fun exchange(callId: String, portal: PortalRef, m: PhoneCallMedia, sdp: String?, left: Int) {
        val endpoint = endpoints[portal.sessionId]
        val client = client()
        var retry = false
        val answer = if (sdp == null || endpoint == null || client == null) null else try {
            client.offer(endpoint, callId, portal.portalId, sdp)
        } catch (e: CancellationException) { throw e } catch (e: CallClientException) {
            retry = e.status == HTTP_CONFLICT && left > 1; null
        } catch (e: Exception) { Log.w(TAG, "offer failed: ${e.javaClass.simpleName}"); null }
        val stillHere = state.value.call?.let { it.id == callId && it.isMember(portal.sessionId) } == true && mutableMedia.value === m
        if (!stillHere) return
        if (answer == null && retry && sdp != null) { delay(LEG_RETRY_MS); exchange(callId, portal, m, sdp, left - 1); return }
        if (answer == null) { dispatch(PhoneCallEvent.OfferDone(callId, false, now(), portal.sessionId)); return }
        m.applyAnswer(portal.sessionId, answer) { ok -> dispatch(PhoneCallEvent.OfferDone(callId, ok, now(), portal.sessionId)) }
    }

    // --- polling ---------------------------------------------------------------------------

    /** Short polls while open or in a call; parked long-polls while background ringing listens; else nothing. */
    private fun syncPolling() {
        if (!::app.isInitialized) return
        val active = foreground || state.value.call != null
        if (active) startPolling() else stopPolling()
        // Parked loops end themselves after their in-flight poll once they shouldn't listen any more.
        if (!active && standby.value == CallStandbyPolicy.Mode.LISTENING) startParking()
    }

    /**
     * One loop reads which Portals are paired and gives each its own loop. Those end by themselves
     * once [pace] is null, after their request under way (it may be carrying a ring).
     */
    private fun startPolling() {
        if (pollJob?.isActive == true) return
        pollJob = scope.launch {
            CallPollLoop.run(pace, SystemClock::elapsedRealtime) {
                refreshSessions()
                if (client() != null) endpoints.keys.forEach(::startPortalLoop)
                true
            }
        }
    }

    private fun startPortalLoop(sessionId: String) {
        if (pollJobs[sessionId]?.isActive == true) return
        pollJobs[sessionId] = scope.launch {
            CallPollLoop.run(pace, SystemClock::elapsedRealtime, paired = { sessionId in endpoints }) {
                endpoints[sessionId]?.let { pollOne(it, 0L) } != null
            }
        }
    }

    private fun stopPolling() { pollJob?.cancel(); pollJob = null }

    /**
     * One loop per paired Portal, each poll parked there for up to 25 s. A parked request is never
     * cancelled midway (it may be carrying a ring); its result is always handled, then the loop
     * re-checks whether it should still be listening.
     */
    private fun startParking() = scope.launch {
        refreshSessions()
        for (sessionId in endpoints.keys) {
            if (parkJobs[sessionId]?.isActive == true) continue
            parkJobs[sessionId] = scope.launch {
                CallParkLoop.run(
                    endpoint = { endpoints[sessionId] },
                    reload = ::refreshSessions,
                    plan = { asked, granted -> CallStandbyPolicy.plan(state.value.call != null, foreground, standby.value, asked, granted) },
                ) { endpoint, waitMs -> pollOne(endpoint, waitMs)?.waitMs }
                parkJobs.remove(sessionId)
            }
        }
    }

    private suspend fun refreshSessions() {
        val sessions = try { FileCompanionSessionStore.create(app).load() } catch (e: CancellationException) { throw e } catch (_: Exception) { return }
        endpoints = sessions.associate { it.device.id to CallEndpoint(it.device.id, it.device.endpoint, it.token) }
        mutableContacts.update { CallContacts.sync(it, sessions.map { s -> s.device.id to s.device.name }) }
    }

    /** Polls one Portal and handles everything it said; null when the request failed. */
    private suspend fun pollOne(endpoint: CallEndpoint, waitMs: Long): PollResult? {
        val client = client() ?: return null
        val background = standby.value != CallStandbyPolicy.Mode.OFF
        val askedAt = SystemClock.elapsedRealtime()
        val result = try { client.poll(endpoint, phoneName(), aliases(), background, waitMs) }
        catch (e: CancellationException) { throw e } catch (e: Exception) { noteTrouble(endpoint, e); return null }
        val t = now()
        val heardAt = SystemClock.elapsedRealtime()
        PortalTroubleBoard.shared.clear(endpoint.sessionId)
        mutableContacts.update { CallContacts.polled(it, endpoint.sessionId, result.portal, t) }
        val directory = directory()
        val wanted = LateRings.sort(result)
        wanted.messages.forEach { dispatch(PhoneCallEvent.FromPortal(endpoint.sessionId, result.portal.id, it, t, directory, heardAt)) }
        wanted.missed?.let { dispatch(PhoneCallEvent.RingMissed(endpoint.sessionId, result.portal.id, it, t)) }
        if (result.portalIdle) dispatch(PhoneCallEvent.PortalIdle(endpoint.sessionId, askedAt, t))
        if (result.videoMessages.isNotEmpty()) PhoneMessages.collect(endpoint, result.portal.name, result.videoMessages)
        return result
    }

    /** Why [endpoint]'s Portal didn't answer, for its row and the "Pair again" cards. */
    private suspend fun noteTrouble(endpoint: CallEndpoint, error: Exception) {
        val key = PrefsHouseholdKeySource(app).peek() ?: return
        val trouble = probe.of(endpoint, key, error)
        // Paired again (or forgotten) meanwhile: that answer was about the old pairing.
        if (endpoints[endpoint.sessionId]?.token != endpoint.token) return
        mutableContacts.update { CallContacts.failed(it, endpoint.sessionId, trouble) }
        if (trouble == null) PortalTroubleBoard.shared.clear(endpoint.sessionId)
        else PortalTroubleBoard.shared.report(endpoint.sessionId, trouble)
    }

    /** Our id on each paired Portal whose id we know: Portals name us to each other with it. */
    private fun aliases(): Map<String, String> = contacts.value.mapNotNull { c ->
        val id = c.portal?.id ?: return@mapNotNull null
        val endpoint = endpoints[c.sessionId] ?: return@mapNotNull null
        id to CallSigner.phoneId(endpoint.token)
    }.toMap()

    private fun directory(): Map<String, PortalRef> = contacts.value.mapNotNull { c -> c.ref()?.let { it.portalId to it } }.toMap()

    fun endpoint(sessionId: String): CallEndpoint? = endpoints[sessionId]

    /** Something still runs out by the clock: a call, its last screen, or a call asked back. */
    private val PhoneCallState.busy: Boolean get() = call != null || ended != null || pull != null

    private fun syncTimers() {
        val s = state.value
        if (s.busy && tickJob?.isActive != true) {
            tickJob = scope.launch {
                while (isActive && state.value.busy) {
                    delay(TICK_MS)
                    dispatch(PhoneCallEvent.Tick(now()))
                }
            }
        }
        syncPolling()
    }

    internal fun client(): CallClient? {
        val key = PrefsHouseholdKeySource(app).peek()
        mutableReady.value = key != null
        return key?.let { CallClient(http, CallSigner(it)) }
    }

    private fun phoneName() = DinnerRepository.phoneName(app)
    private fun now() = System.currentTimeMillis()
    private fun newId() = ByteArray(ID_BYTES).also(random::nextBytes).joinToString("") { "%02x".format(it) }
}
