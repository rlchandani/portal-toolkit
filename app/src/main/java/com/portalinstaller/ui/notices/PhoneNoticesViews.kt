/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.ui.notices

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.portalinstaller.data.notices.PhoneNotices
import com.portalinstaller.ui.controlcenter.ActionRow
import com.portalinstaller.ui.controlcenter.GroupCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Android's own question about notices, from wherever it comes up first (after pairing, Calls, a timer, sharing).
 * Every page asks through this, so a person is asked once; after a no, Settings has the way back ([NoticesOffRow]).
 */
@Composable
fun rememberNoticeQuestion(): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    return {
        scope.launch {
            if (withContext(Dispatchers.IO) { PhoneNotices.shouldAsk(context, connected = true) }) {
                permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                PhoneNotices.markAsked(context)
            }
        }
    }
}

/** Asks as soon as a Portal is [connected] (right after the first pairing). */
@Composable
fun AskForNotices(connected: Boolean) {
    val ask = rememberNoticeQuestion()
    LaunchedEffect(connected) { if (connected) ask() }
}

/** Settings › This phone: only there while notices are off; looks again whenever the app is back in front. */
@Composable
fun NoticesOffRow() {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var off by remember { mutableStateOf(false) }
    LaunchedEffect(context, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { off = !PhoneNotices.allowed(context) }
    }
    if (off) GroupCard(Modifier.testTag("settings-notices-off")) {
        ActionRow("Notices are off", "Doorbell, message, timer and update notices don’t show on this phone. Tap to turn them on.") {
            PhoneNotices.openSettings(context)
        }
    }
}
