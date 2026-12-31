/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.ui.controlcenter

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.portalinstaller.MainActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Where a notice leads. [cameras]: the House tab opens on its cameras. */
internal data class NoticePlace(val tab: CenterTab, val detail: CenterDetail = CenterDetail.NONE, val cameras: Boolean = false)

/** The pages a notice may open. MainActivity is exported, so a name from an intent counts only when it is one of these. */
enum class NoticePage(internal val wire: String, internal val place: NoticePlace) {
    TIMERS("timers", NoticePlace(CenterTab.HOME, CenterDetail.TIMERS)),
    CALLS("calls", NoticePlace(CenterTab.HOME, CenterDetail.CALLS)),
    DOORBELL("doorbell", NoticePlace(CenterTab.HOUSE, cameras = true)),
    /** Home carries the update banner. */
    UPDATE("update", NoticePlace(CenterTab.HOME));

    internal companion object {
        fun of(wire: String?): NoticePage? = entries.firstOrNull { it.wire == wire }
    }
}

/** A tapped notice opens Portal Toolkit on its page ([RemoteLaunch] does the same for the share sheet). */
object NoticeLaunch {
    internal const val EXTRA_PAGE = "com.portalinstaller.NOTICE_PAGE"

    /** The app that is already open comes to the front and gets the intent; without these a second copy opens on top. */
    const val REUSE_OPEN_APP = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP

    private val pendingFlow = MutableStateFlow<NoticePage?>(null)

    /** The page to open next, until [consume]d by the control center. */
    internal val pending: StateFlow<NoticePage?> = pendingFlow.asStateFlow()

    fun intent(context: Context, page: NoticePage): Intent = Intent(context, MainActivity::class.java)
        .putExtra(EXTRA_PAGE, page.wire).addFlags(REUSE_OPEN_APP)

    /** [requestCode] must not be shared with a notice for another page: Android ignores extras when it compares two of these. */
    fun pendingIntent(context: Context, requestCode: Int, page: NoticePage): PendingIntent =
        PendingIntent.getActivity(context, requestCode, intent(context, page),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    /** Reads (and strips) the page from an intent MainActivity received. */
    fun accept(intent: Intent?) {
        val name = intent?.getStringExtra(EXTRA_PAGE) ?: return
        intent.removeExtra(EXTRA_PAGE)
        // Opened again from the recent apps: Android repeats the old intent, but nobody tapped a notice.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        NoticePage.of(name)?.let { pendingFlow.value = it }
    }

    internal fun consume(page: NoticePage) { pendingFlow.compareAndSet(page, null) }
}
