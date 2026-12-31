/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.ui.controlcenter

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LayoutWidgetKindsTest {
    /** `widgetKinds` as the Portal sends it (its RemoteLayoutPolicy.kinds, sorted). */
    private val portalKinds = listOf("alarm", "calendar", "calls", "chores", "crypto", "ha", "news", "options",
        "photo_memory", "quick_controls", "routines", "sports", "stocks", "timers", "today", "todo", "weather", "wifi",
        "world_clock", "world_clock_digital")

    private fun layout(kinds: List<String>?, vararg widgets: JSONObject) = JSONObject()
        .put("assignments", JSONObject()).put("homeOrder", JSONArray())
        .put("gridOrder", JSONArray()).put("gridSlots", JSONArray())
        .put("widgets", JSONArray(widgets.toList()))
        .apply { if (kinds != null) put("widgetKinds", JSONArray(kinds)) }

    private fun custom(kind: String) = JSONObject().put("id", 0).put("package", "").put("class", "")
        .put("kind", kind).put("customId", "$kind:one").put("spanX", 2).put("spanY", 2)

    @Test fun everyWidgetThePortalHasIsOfferedAndCanBeAdded() {
        val offered = LayoutPanelDraft.offered(layout(portalKinds))
        assertEquals(portalKinds.toSet(), offered.keys)
        assertEquals("every widget has its own name", portalKinds.size, offered.values.toSet().size)
        portalKinds.forEach { kind ->
            val added = LayoutPanelDraft.addWidget(layout(portalKinds), kind).getJSONArray("widgets")
            assertEquals(kind, 1, added.length())
            assertEquals(kind, added.getJSONObject(0).getString("kind"))
            assertTrue(added.getJSONObject(0).getString("customId").startsWith("$kind:"))
        }
    }

    @Test fun theWidgetsThatWereMissingHaveTheirNames() {
        val names = mapOf("world_clock_digital" to "Digital world clock", "routines" to "Routines", "wifi" to "Wi-Fi",
            "chores" to "Chores", "calls" to "Calls", "sports" to "Sports")
        names.forEach { (kind, name) -> assertEquals(name, LayoutPanelDraft.widgetTitle(custom(kind))) }
    }

    @Test fun onlyWhatThisPortalListsIsOfferedOrAdded() {
        val older = layout(listOf("weather", "today"))
        assertEquals(setOf("weather", "today"), LayoutPanelDraft.offered(older).keys)
        assertEquals(older.toString(), LayoutPanelDraft.addWidget(older, "chores").toString())
    }

    @Test fun aKindThisAppCannotNameIsNotOfferedButKeepsAReadableRow() {
        val newer = layout(portalKinds + "aquarium", custom("aquarium"))
        assertFalse("aquarium" in LayoutPanelDraft.offered(newer))
        assertEquals("Other widget", LayoutPanelDraft.widgetTitle(custom("aquarium")))
        assertEquals("Other widget", layoutTileTitle("widget-tile:custom:aquarium:one", newer))
    }

    @Test fun boundAppWidgetsShowTheirPackageAndNeverAnEmptyRow() {
        val bound = JSONObject().put("id", 42).put("kind", "appwidget").put("package", "com.example.provider")
        assertEquals("com.example.provider", LayoutPanelDraft.widgetTitle(bound))
        assertEquals("App widget", LayoutPanelDraft.widgetTitle(JSONObject(bound.toString()).put("package", "")))
    }

    @Test fun aLayoutWithoutAListOffersEveryKind() {
        assertEquals(portalKinds.toSet(), LayoutPanelDraft.offered(layout(null)).keys)
    }
}
