/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.calls

/**
 * Whether the call [callId] is the one that rings now. Answering opens the microphone and the camera, so an answer (or a
 * decline) counts only for the ring it was given to, never for one that came after it.
 */
fun PhoneCallState.rings(callId: String): Boolean = call?.let { it.id == callId && it.phase == PhonePhase.RINGING_IN } == true
