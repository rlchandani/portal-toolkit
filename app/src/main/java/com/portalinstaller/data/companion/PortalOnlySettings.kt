/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.companion

import org.json.JSONObject

/**
 * Switches only a person at the Portal may change (drop-ins open its camera) or turn on (Hey Jarvis opens its
 * microphone). A settings answer lists them as `refused`; anything else in the same write still applies. Pure.
 */
object PortalOnlySettings {
    /** Setting keys this answer refused; none from an older Hearthpane. */
    fun refused(response: JSONObject): Set<String> {
        val list = response.optJSONArray("refused") ?: return emptySet()
        return (0 until list.length()).mapNotNull { list.opt(it) as? String }.toSet()
    }

    /**
     * "Only someone at Living can turn this on." [patch] is what was sent and [refused] the keys in it that stayed as
     * they were; when more was sent they are named. [restSaved]: everything else in [patch] applied.
     */
    fun message(portal: String, patch: JSONObject, refused: Set<String>, controls: List<SettingControl>, restSaved: Boolean): String {
        val turnsOn = refused.all { patch.opt(it) == true }
        val others = patch.length() > refused.size
        val names = refused.joinToString(" and ") { key -> "“${title(key, controls)}”" }
        val sentence = when {
            others || refused.size > 1 -> "Only someone at $portal can ${if (turnsOn) "turn on" else "change"} $names."
            turnsOn -> "Only someone at $portal can turn this on."
            else -> "Only someone at $portal can change this."
        }
        return if (others && restSaved) "$sentence The rest is saved." else sentence
    }

    private fun title(key: String, controls: List<SettingControl>): String =
        controls.firstOrNull { it.key == key }?.title?.takeIf { it.isNotBlank() && it != key } ?: CompanionGroupSettings.humanizedTitle(key)
}
