/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.calls

import com.portalinstaller.data.calls.PhoneCallEffect as Fx
import com.portalinstaller.data.calls.PhoneCallEvent as Ev
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A ring the Portal has given up stays quiet; a real one always rings. From the Portal's answer to what the phone does. */
class LateRingsTest {
    private val t0 = 1_000_000L
    private val me = CallSigner.phoneId(PortalSide.TOKEN)
    private val first = "0123456789abcdef"
    private val second = "fedcba9876543210"

    private fun ring(id: String, move: Boolean = false) = msg("call_ring", id, JSONObject().put("k", "c").put("v", true).put("fn", "Kitchen").put("mv", move))
    private fun end(id: String) = msg("call_end", id, JSONObject().put("e", "c"))
    private fun msg(type: String, id: String, b: JSONObject) = JSONObject().put("t", type).put("b", b.put("i", id).put("to", me))

    /** [inCall] null: a Portal that doesn't say. */
    private fun answer(inCall: Boolean?, vararg messages: JSONObject): PollResult = CallWire.parsePoll(JSONObject().put("ok", true)
        .put("portal", JSONObject().put("id", PortalSide.PORTAL_ID).put("name", "Kitchen").apply { inCall?.let { put("inCall", it) } })
        .put("msgs", JSONArray(messages.toList())), me)!!

    /** The phone after this answer, as [PhoneCalls] takes it in. */
    private fun hears(state: PhoneCallState, result: PollResult, askedAt: Long = t0, now: Long = askedAt + 50, session: String = "s1"): PhoneCallStep {
        val wanted = LateRings.sort(result)
        val events = wanted.messages.map { Ev.FromPortal(session, result.portal.id, it, now) } +
            listOfNotNull(wanted.missed?.let { Ev.RingMissed(session, result.portal.id, it, now) }) +
            listOfNotNull(Ev.PortalIdle(session, askedAt, now).takeIf { result.portalIdle })
        return events.fold(PhoneCallStep(state)) { s, e -> PhoneCallMachine.reduce(s.state, e).let { it.copy(effects = s.effects + it.effects) } }
    }

    private fun rings(step: PhoneCallStep, id: String) {
        assertEquals(id, step.state.call?.id)
        assertEquals(PhonePhase.RINGING_IN, step.state.call?.phase)
        assertEquals(listOf(id), step.effects.filterIsInstance<Fx.ShowIncoming>().map { it.call.id })
        assertTrue(Fx.StartRingtone in step.effects)
        assertTrue("nobody is told busy", step.effects.none { it is Fx.SendReply && it.reply == PortalReply.BUSY })
    }

    private fun quietButTold(step: PhoneCallStep, id: String) {
        assertNull(step.state.call)
        assertEquals(PhoneCallState(), step.state)
        val notice = step.effects.single() as Fx.NotifyMissed
        assertEquals(listOf(id, "Kitchen", PhoneEndReason.MISSED), listOf(notice.ended.id, notice.ended.portal.name, notice.ended.reason))
    }

    @Test fun aRingThePortalGaveUpStaysQuietAndIsAMissedCall() = quietButTold(hears(PhoneCallState(), answer(false, ring(first))), first)

    @Test fun aRingAtTheLastMomentStillRings() = rings(hears(PhoneCallState(), answer(true, ring(first))), first)

    @Test fun aPortalThatDoesNotSayRingsAsBefore() {
        assertFalse(answer(null).portalIdle)
        rings(hears(PhoneCallState(), answer(null, ring(first))), first)
    }

    @Test fun aCallCancelledBeforeThePhoneAskedStaysQuiet() {
        quietButTold(hears(PhoneCallState(), answer(false, ring(first), end(first))), first)
        quietButTold(hears(PhoneCallState(), answer(true, ring(first), end(first))), first)
    }

    @Test fun ofTwoCallsInARowTheRealOneRings() {
        val step = hears(PhoneCallState(), answer(true, ring(first), ring(second)))
        rings(step, second)
        assertTrue("no missed call while they are calling", step.effects.none { it is Fx.NotifyMissed })
        rings(hears(PhoneCallState(), answer(true, ring(first), end(first), ring(second))), second)
    }

    @Test fun ofTwoCallsThatAreOverTheLastIsMissed() = quietButTold(hears(PhoneCallState(), answer(false, ring(first), ring(second))), second)

    @Test fun invitedAgainAfterAnEndRings() = rings(hears(PhoneCallState(), answer(true, ring(first), end(first), ring(first))), first)

    @Test fun callingAgainWhileTheFirstStillRingsRingsForTheSecond() {
        val ringing = hears(PhoneCallState(), answer(true, ring(first))).state
        rings(hears(ringing, answer(true, ring(second)), askedAt = t0 + 5_000), second)
    }

    @Test fun askedIntoTheGroupCallAgainThePhoneSaysThatItRings() {
        val ringing = hears(PhoneCallState(), answer(true, ring(first))).state
        val again = hears(ringing, answer(true, ring(first)), askedAt = t0 + 6_000)
        assertEquals(listOf(Fx.SendReply(first, ringing.call!!.portal, PortalReply.RINGING), Fx.ShowIncoming(again.state.call!!)), again.effects)
        val fullTime = PhoneCallTimings.RING_MS + PhoneCallTimings.RING_GRACE_MS
        assertEquals("rings its full time from now on", PhonePhase.RINGING_IN,
            PhoneCallMachine.reduce(again.state, Ev.Tick(t0 + 6_000 + fullTime)).state.call?.phase)
        val answered = PhoneCallMachine.reduce(again.state, Ev.Answer(audioOnly = false, now = t0 + 7_000)).state
        assertEquals("a repeat after Answer changes nothing", PhoneCallStep(answered),
            hears(answered, answer(true, ring(first)), askedAt = t0 + 8_000))
    }

    @Test fun askedAgainItCountsWhatTheNewRingAsksFor() {
        fun again(before: Boolean, now: Boolean) = hears(hears(PhoneCallState(), answer(true, ring(first, move = before))).state,
            answer(true, ring(first, move = now)), askedAt = t0 + 6_000).state.call!!.move
        assertEquals("added first, now the call moves here", PhoneMove(from = "s1", sinceMs = t0 + 6_050), again(before = false, now = true))
        assertNull("a move first, now only added", again(before = true, now = false))
    }

    @Test fun settingThePhonesClockBackDoesNotStopARing() {
        val ring = LateRings.sort(answer(true, ring(first))).messages.single()
        val ringing = PhoneCallMachine.reduce(PhoneCallState(),
            Ev.FromPortal("s1", PortalSide.PORTAL_ID, ring, now = t0 - 3_600_000, heardAt = 5_000)).state
        assertEquals(ringing, PhoneCallMachine.reduce(ringing, Ev.PortalIdle("s1", askedAt = 4_900, now = t0 - 3_599_000)).state)
        assertNull(PhoneCallMachine.reduce(ringing, Ev.PortalIdle("s1", askedAt = 5_100, now = t0 - 3_599_000)).state.call)
    }

    @Test fun ringingStopsWhenThePortalGivesUpMeanwhile() {
        val ringing = hears(PhoneCallState(), answer(true, ring(first))).state
        val step = hears(ringing, answer(false), askedAt = t0 + 1_000)
        assertNull(step.state.call)
        assertEquals(PhoneEndReason.MISSED, step.state.ended?.reason)
        assertTrue(Fx.StopRingtone in step.effects && step.effects.any { it is Fx.NotifyMissed })
        assertNotNull("still ringing there", hears(ringing, answer(true), askedAt = t0 + 1_000).state.call)
    }

    @Test fun anAnswerAskedForBeforeTheRingDoesNotStopIt() {
        val ringing = hears(PhoneCallState(), answer(true, ring(first))).state
        assertEquals(ringing, hears(ringing, answer(false), askedAt = t0 - 1_000, now = t0 + 100).state)
    }

    @Test fun anotherPortalWithoutACallDoesNotStopIt() {
        val ringing = hears(PhoneCallState(), answer(true, ring(first))).state
        assertEquals(ringing, hears(ringing, answer(false), askedAt = t0 + 1_000, session = "s2").state)
    }

    @Test fun anIdlePortalEndsNothingButARing() {
        val ringing = hears(PhoneCallState(), answer(true, ring(first))).state
        val answered = PhoneCallMachine.reduce(ringing, Ev.Answer(audioOnly = false, now = t0 + 500)).state
        assertEquals(answered, hears(answered, answer(false), askedAt = t0 + 1_000).state)
        assertEquals(PhoneCallStep(answered), hears(answered, answer(false, ring(second)), askedAt = t0 + 1_000))
    }

    @Test fun aLateMoveIsNoMissedCall() =
        assertEquals(PhoneCallStep(PhoneCallState()), hears(PhoneCallState(), answer(false, ring(first, move = true))))

    @Test fun otherMessagesPassUntouched() {
        val result = answer(false, msg("call_go", first, JSONObject()), end(second))
        assertEquals(WantedMessages(result.messages), LateRings.sort(result))
    }
}
