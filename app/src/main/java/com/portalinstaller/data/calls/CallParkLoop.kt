/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.calls

import kotlinx.coroutines.delay

/**
 * Listens to one Portal while the app is in the background, one parked request after the other, until [CallStandbyPolicy]
 * says to stop or the Portal is no longer paired. Pure (JVM-tested).
 *
 * The address is looked up for every request, and read again after a failed one: a Portal that got a new address while
 * this phone was listening rings it again, and its token doesn't go on to the old address.
 */
internal object CallParkLoop {
    /** [poll] answers how long the Portal let the request wait, or null when it failed. */
    suspend fun run(endpoint: () -> CallEndpoint?, reload: suspend () -> Unit, plan: (askedMs: Long, grantedMs: Long) -> CallStandbyPolicy.Plan?,
        poll: suspend (CallEndpoint, Long) -> Long?) {
        var askedMs = 0L
        var grantedMs = 0L
        while (true) {
            val next = plan(askedMs, grantedMs) ?: return
            val granted = poll(endpoint() ?: return, next.waitMs)
            askedMs = next.waitMs
            grantedMs = granted ?: 0L
            if (granted != null) delay(next.delayMs)
            else {
                delay(CallStandbyPolicy.RETRY_MS)
                reload()
            }
        }
    }
}
