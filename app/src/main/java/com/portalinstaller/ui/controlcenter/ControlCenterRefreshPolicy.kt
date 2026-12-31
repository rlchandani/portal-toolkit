/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.ui.controlcenter

internal enum class CenterTab(val label: String, val glyph: String) {
    HOME("Home", "home"), HOUSE("House", "house"), REMOTE("Remote", "remote"), PHOTOS("Photos", "photos"),
    LIST("List", "list"), APPS("Apps", "apps"), SETTINGS("Settings", "settings")
}

/** Bottom-bar tabs. Apps is reached from the Manage apps card on Home, not the bar. */
internal val navigationTabs: List<CenterTab> = CenterTab.entries.filter { it != CenterTab.APPS }

internal enum class CenterDetail { NONE, LAYOUT, SCENES, JARVIS, SNAPSHOTS, OPERATIONS, DINNER, ROUTINES, GUESTS, MUSIC, TIMERS, CHORES, REMINDERS, CALLS }

/** "Pair again" keeps the page it was tapped on; a new Portal starts at the tab, like choosing another one. */
internal fun detailAfterPairing(detail: CenterDetail, again: Boolean): CenterDetail = if (again) detail else CenterDetail.NONE

internal enum class CenterRefresh { STATUS, LAYOUT, SCENES, JARVIS, OPERATIONS, SOURCES, PHOTOS, SETTINGS, APPS, CATALOG }

internal fun visiblePageRefreshes(tab: CenterTab, detail: CenterDetail, showCatalog: Boolean): List<CenterRefresh> =
    when (detail) {
        CenterDetail.LAYOUT -> listOf(CenterRefresh.LAYOUT)
        CenterDetail.SCENES -> listOf(CenterRefresh.SCENES)
        CenterDetail.JARVIS -> listOf(CenterRefresh.JARVIS)
        CenterDetail.OPERATIONS -> listOf(CenterRefresh.OPERATIONS)
        CenterDetail.SNAPSHOTS, CenterDetail.DINNER, CenterDetail.ROUTINES, CenterDetail.GUESTS,
        CenterDetail.MUSIC, CenterDetail.TIMERS, CenterDetail.CHORES, CenterDetail.REMINDERS,
        CenterDetail.CALLS -> emptyList() // feature screens own their refresh
        CenterDetail.NONE -> when (tab) {
            CenterTab.PHOTOS -> listOf(CenterRefresh.SOURCES, CenterRefresh.PHOTOS, CenterRefresh.SETTINGS)
            CenterTab.SETTINGS -> listOf(CenterRefresh.SETTINGS)
            CenterTab.APPS -> listOf(if (showCatalog) CenterRefresh.CATALOG else CenterRefresh.APPS)
            CenterTab.HOME, CenterTab.REMOTE -> emptyList()
            CenterTab.LIST -> emptyList() // the list screen owns its sync
            CenterTab.HOUSE -> emptyList() // Control Center polls its Portal itself
        }
    }

/**
 * Pages of the control center that keep the phone's screen on: the remote, Calls (a sleeping phone
 * can't be rung without "Ring when closed"), and any page while this phone is still [sending] to
 * the Portals (a sleeping phone could stop halfway). Live cameras and
 * the screen mirror hold the screen themselves, calls have their own window.
 */
internal fun keepsScreenOn(tab: CenterTab, detail: CenterDetail, advancedTools: Boolean, sending: Boolean): Boolean =
    sending || (!advancedTools && (detail == CenterDetail.CALLS || detail == CenterDetail.NONE && tab == CenterTab.REMOTE))

internal fun centerRefreshRequests(
    page: List<CenterRefresh>,
    connected: Boolean,
    includeStatus: Boolean,
): List<CenterRefresh> = buildList {
    if (includeStatus) add(CenterRefresh.STATUS)
    // A successful recovery changes connected; the page-entry effect then loads the page once.
    if (connected) addAll(page)
}
