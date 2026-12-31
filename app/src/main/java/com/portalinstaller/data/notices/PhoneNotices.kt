/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.notices

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationManagerCompat

/** When to ask for notices, and what counts as told (pure, JVM-tested). */
object NoticeRules {
    /** From here on Android wants the person's permission for notices. */
    const val ASKS_SINCE_SDK = 33

    /** Once, when a Portal is connected: that is when doorbell, message and update notices start to matter. */
    fun shouldAsk(sdk: Int, connected: Boolean, allowed: Boolean, asked: Boolean): Boolean =
        sdk >= ASKS_SINCE_SDK && connected && !allowed && !asked

    /** Shows the notice for [code] unless one for it (or a newer one) was shown; only a shown one is remembered. */
    fun announceOnce(code: Int, announced: Int, show: () -> Boolean, remember: (Int) -> Unit) {
        if (announced < code && show()) remember(code)
    }
}

/** This phone's switch for Portal Toolkit's notices. */
object PhoneNotices {
    private const val TAG = "ToolkitNotices"
    private const val PREFS = "phone_notices"
    private const val ASKED = "asked"

    /** False without the permission, and also when they were turned off in Android's settings. */
    fun allowed(context: Context): Boolean = NotificationManagerCompat.from(context).areNotificationsEnabled()

    /** [allowed], and [channel] isn't turned off by itself. */
    fun allowed(context: Context, channel: String): Boolean = allowed(context) &&
        context.getSystemService(NotificationManager::class.java)?.getNotificationChannel(channel)?.importance != NotificationManager.IMPORTANCE_NONE

    fun shouldAsk(context: Context, connected: Boolean): Boolean =
        NoticeRules.shouldAsk(Build.VERSION.SDK_INT, connected, allowed(context), prefs(context).getBoolean(ASKED, false))

    fun markAsked(context: Context) = prefs(context).edit().putBoolean(ASKED, true).apply()

    fun openSettings(context: Context) {
        val page = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        runCatching { context.startActivity(page) }.onFailure { Log.w(TAG, "Couldn't open the notification settings") }
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
