/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.calls

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapLatest

/**
 * Asks one Portal for calls again and again, at the pace [PhoneCallTimings.pollEveryMs] says.
 * Pure timing (JVM-tested with a fake clock).
 *
 * A Portal gives up on a ring nobody took after 4 s. So the pace counts from the start of one
 * request to the start of the next, a slow answer adds nothing, and each Portal has its own loop:
 * one that is switched off can't hold up the others. A faster pace (the Calls page opened, a ring
 * came in) counts at once, also in the middle of a wait.
 */
object CallPollLoop {
    /** Runs until [pace] is null or [paired] is false. An [ask] under way is never cut off: it may carry a ring. */
    suspend fun run(pace: StateFlow<Long?>, clock: () -> Long, paired: () -> Boolean = { true }, ask: suspend () -> Boolean) {
        var failures = 0
        while (pace.value != null && paired()) {
            val started = clock()
            failures = if (ask()) 0 else failures + 1
            awaitNext(pace, clock, started, clock(), failures)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun awaitNext(pace: StateFlow<Long?>, clock: () -> Long, started: Long, ended: Long, failures: Int) {
        pace.mapLatest { every -> if (every != null) delay(waitMs(every, started, ended, failures, clock())) }.first()
    }

    internal fun waitMs(every: Long, started: Long, ended: Long, failures: Int, now: Long): Long {
        val rest = if (failures < 2) MIN_REST_MS else FAILED_REST_MS
        return (maxOf(started + every, ended + rest) - now).coerceIn(0L, every)
    }

    /** After a slow answer, and after one lost request: the Portal is likely there and may be ringing. */
    const val MIN_REST_MS = 250L
    /** From the second request in a row without an answer, so that a Portal that is off isn't asked without a pause. */
    const val FAILED_REST_MS = 1_500L
}
