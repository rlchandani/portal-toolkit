/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.ui.controlcenter

import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.portalinstaller.data.companion.CompanionDevice
import com.portalinstaller.data.companion.DiscoveredPortal
import com.portalinstaller.data.companion.PortalAddress
import com.portalinstaller.data.companion.PortalTrouble
import com.portalinstaller.data.companion.PortalTroubles
import java.text.Normalizer

/** Words and choices for "Pair again" (pure, JVM-tested). */
internal object PairAgain {
    private const val HOW = "On the Portal, open Settings › Phone Remote › Show pairing code, then pair again."

    fun title(name: String) = "Pair $name again"

    fun text(trouble: PortalTrouble): String = when (trouble) {
        PortalTrouble.KEY_DIFFERS -> "This Portal doesn’t share your household key with this phone, so calls can’t work. $HOW"
        else -> "This phone's pairing ended. It was removed on the Portal, or not used for a long time. $HOW"
    }

    /** Above the address, when a known Portal is paired again. [address] is what the field holds. */
    fun addressHint(name: String, looking: Boolean, proven: String?, address: String): String = when {
        looking -> "Looking for $name…"
        proven != null && address == proven -> "$name proved that it is at this address."
        else -> "Enter the address that $name shows beside its code right now. The saved one isn’t filled in, because another device may have it."
    }

    /** Home: paired Portals besides the viewed one (it has its own card) whose pairing ended, e.g. noticed by the doorbell. */
    fun others(devices: List<CompanionDevice>, activeId: String?, troubles: PortalTroubles): List<CompanionDevice> =
        devices.filter { it.id != activeId && troubles.of(it.id) == PortalTrouble.PAIRING_ENDED }
}

/** A Portal found on the network, as the pairing dialog offers it. Anybody can announce one, under any name. */
internal data class OfferedPortal(val address: String, val name: String, val endpoint: String) {
    companion object {
        private const val MOST = 5
        private const val NAME_LENGTH = 40
        private val UNSEEN = setOf(CharCategory.CONTROL, CharCategory.FORMAT, CharCategory.LINE_SEPARATOR, CharCategory.PARAGRAPH_SEPARATOR,
            CharCategory.PRIVATE_USE, CharCategory.SURROGATE, CharCategory.UNASSIGNED)
        private val ADDRESS = listOf(Regex("""\d{1,3}\s*\.\s*\d{1,3}\s*\.\s*\d{1,3}"""), Regex(""":\s*\d{2,}"""), Regex("""://"""),
            Regex("""[0-9a-fA-F]*:[0-9a-fA-F]*:"""), Regex("""^\S+\.\S{2,}$"""))

        fun of(found: List<DiscoveredPortal>): List<OfferedPortal> = found.mapNotNull { portal ->
            cleanName(portal.name)?.let { OfferedPortal(PortalAddress.short(portal.endpoint), it, portal.endpoint) }
        }.take(MOST)

        /** One short line of visible characters; null when nothing is left or when it could be taken for an address. */
        fun cleanName(raw: String): String? {
            // NFKC turns look-alikes such as wide digits and one-dot leaders into what they look like.
            val plain = Normalizer.normalize(raw, Normalizer.Form.NFKC).map { if (it.category in UNSEEN) ' ' else it }.joinToString("")
                .replace(Regex("""\s+"""), " ").trim()
            if (plain.isEmpty() || ADDRESS.any { it.containsMatchIn(plain) }) return null
            return if (plain.length <= NAME_LENGTH) plain else plain.take(NAME_LENGTH - 1).trim() + "…"
        }
    }
}

/** A removed phone, one unused for 180 days, or one with another household key: offer the fix. */
@Composable
internal fun PairAgainCard(name: String, trouble: PortalTrouble, enabled: Boolean = true, onPair: () -> Unit) {
    GroupCard {
        Text(PairAgain.title(name), style = MaterialTheme.typography.titleMedium)
        Text(PairAgain.text(trouble))
        Button(onClick = onPair, enabled = enabled) { Text("Pair again") }
    }
}

/** On a page that no Portal can fill: one card for each Portal in [ended], instead of "Can't reach your Portals". */
internal fun LazyListScope.pairAgainItems(ended: List<CompanionDevice>, onPairAgain: (String) -> Unit) {
    items(ended, key = { "pair-${it.id}" }) { device ->
        PairAgainCard(device.name, PortalTrouble.PAIRING_ENDED) { onPairAgain(device.id) }
    }
}
