/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.ui.calls

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.portalinstaller.data.calls.CallDirection
import com.portalinstaller.data.calls.PhoneCallState
import com.portalinstaller.data.calls.PhoneCalls
import com.portalinstaller.data.calls.PhonePhase
import com.portalinstaller.data.calls.rings
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * The full-screen call: outgoing, incoming (also from the notification's full-screen intent),
 * in call and ended. Closes itself when there is nothing left to show.
 */
class PhoneCallActivity : ComponentActivity() {
    /** The ring that Answer was tapped for in its notice, until it is handled. */
    private var answerFor by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) { setShowWhenLocked(true); setTurnScreenOn(true) }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Not when Android makes this page again: it repeats the old intent, but nobody tapped.
        if (savedInstanceState == null) answerFor = intent?.getStringExtra(EXTRA_ANSWER_CALL)
        // Not from the page's content: that stands still while the page is covered or the screen is off, and the page would stay.
        lifecycleScope.launch {
            PhoneCalls.state.first { !it.hasScreen }
            finishAndRemoveTask()
        }
        setContent { CallRoot(answerFor, onAnswerHandled = { answerFor = null }) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(EXTRA_ANSWER_CALL)?.let { answerFor = it }
    }

    companion object {
        private const val TAG = "ToolkitCalls"
        private const val EXTRA_ANSWER_CALL = "answer_call"

        /**
         * With the page's own taskAffinity (manifest) this finds the call screen that is there, or opens one: never a second.
         * [answerCallId]: Answer was tapped for this call.
         */
        fun intent(context: Context, answerCallId: String? = null): Intent = Intent(context, PhoneCallActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra(EXTRA_ANSWER_CALL, answerCallId)

        fun open(context: Context) {
            runCatching { context.startActivity(intent(context)) }
                .onFailure { Log.w(TAG, "call screen not opened: ${it.javaClass.simpleName}") }
        }
    }
}

/** A call, or the card that tells how the last one ended. Without either the call page closes. */
internal val PhoneCallState.hasScreen: Boolean get() = call != null || ended != null

@Composable
private fun CallRoot(answerFor: String?, onAnswerHandled: () -> Unit) {
    val state by PhoneCalls.state.collectAsStateWithLifecycle()
    val media by PhoneCalls.media.collectAsStateWithLifecycle()
    val answer = rememberAnswer()
    LaunchedEffect(answerFor) {
        if (answerFor == null) return@LaunchedEffect
        onAnswerHandled()
        answer(answerFor, false)
    }
    BackHandler { if (state.call == null) PhoneCalls.dismissEnded() }
    Box(Modifier.fillMaxSize().background(CallColors.VideoBg)) { Screen(state, media, answer) }
}

@Composable
private fun Screen(state: PhoneCallState, media: com.portalinstaller.data.calls.PhoneCallMedia?, answer: (String, Boolean) -> Unit) {
    val call = state.call
    val ended = state.ended
    when {
        call == null -> ended?.let { EndedCallScreen(it) }
        call.phase == PhonePhase.RINGING_IN -> IncomingCallScreen(call) { audioOnly -> answer(call.id, audioOnly) }
        call.direction == CallDirection.OUTGOING && call.phase.beforeAnswer -> OutgoingCallScreen(call)
        else -> InCallScreen(call, media)
    }
}

/**
 * Answer, asking for the mic (and the camera for video) first. Without the mic the call can't
 * go ahead, so it's declined; without the camera it carries on as audio. What was allowed counts only
 * for the call that asked: another one may ring by the time the question is answered.
 */
@Composable
internal fun rememberAnswer(): (String, Boolean) -> Unit {
    val context = LocalContext.current
    var askedFor by rememberSaveable { mutableStateOf<String?>(null) }
    var audioOnly by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        val callId = askedFor ?: return@rememberLauncherForActivityResult
        askedFor = null
        // Android gave no reply at all (the question was cut off): nobody refused, so the call keeps ringing.
        if (granted.isEmpty()) return@rememberLauncherForActivityResult
        val mic = granted[Manifest.permission.RECORD_AUDIO] ?: has(context, Manifest.permission.RECORD_AUDIO)
        val camera = granted[Manifest.permission.CAMERA] ?: has(context, Manifest.permission.CAMERA)
        if (mic) PhoneCalls.answer(callId, audioOnly || !camera) else PhoneCalls.decline(callId)
    }
    return { callId, only ->
        val wanted = callPermissions(video = !only).filterNot { has(context, it) }
        when {
            !PhoneCalls.state.value.rings(callId) -> Unit
            wanted.isEmpty() -> PhoneCalls.answer(callId, only)
            else -> {
                // One question at a time: Android answers a second one at once with nothing, and the reply to the first is lost.
                val open = askedFor != null
                askedFor = callId
                audioOnly = only
                if (!open) launcher.launch(wanted.toTypedArray())
            }
        }
    }
}

internal fun callPermissions(video: Boolean): List<String> =
    listOfNotNull(Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA.takeIf { video })

internal fun has(context: Context, permission: String) =
    context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
