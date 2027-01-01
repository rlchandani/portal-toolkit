/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.ui.controlcenter

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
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

/**
 * A Portal found on the network, as the pairing dialog offers it. Anybody can announce one, under any name.
 * [name] is null when what it calls itself isn't fit to be shown.
 */
internal data class OfferedPortal(val address: String, val name: String?, val endpoint: String) {
    val nameLine: String get() = name?.let { "calls itself “$it”" } ?: "Its name can’t be shown"

    companion object {
        private const val MOST = 5
        private const val NAME_LENGTH = 40
        private const val MOST_DIGITS = 4
        private const val MOST_NUMBERS = 2
        private const val MOST_MARKS = 3
        private const val HARMLESS = " '’-&()[]"

        /** Those with a name first, so that the others can't push them out. */
        fun of(found: List<DiscoveredPortal>): List<OfferedPortal> =
            found.map { OfferedPortal(PortalAddress.short(it.endpoint), cleanName(it.name), it.endpoint) }
                .sortedBy { it.name == null }.take(MOST)

        /**
         * One short line of letters, digits, spaces and a few harmless marks, in any language; null for everything else. An
         * address needs more numbers than a room name may have, whatever stands between them.
         */
        fun cleanName(raw: String): String? {
            val points = Normalizer.normalize(raw, Normalizer.Form.NFKC).trim(' ').codePoints().toArray()
            if (points.isEmpty() || points.indices.any { !isAllowed(points, it) }) return null
            val digits = points.indices.filter { Character.isDigit(points[it]) }
            val numbers = digits.count { it == 0 || !Character.isDigit(points[it - 1]) }
            if (digits.size > MOST_DIGITS || numbers > MOST_NUMBERS) return null
            // "2" and "87" joined by a letter that looks like a colon or a dot.
            if (numbers > 1 && (digits.first()..digits.last()).none { points[it].toChar() in HARMLESS }) return null
            val line = if (points.size <= NAME_LENGTH) String(points, 0, points.size) else String(points, 0, NAME_LENGTH - 1).trim() + "…"
            return line.replace(Regex(" +"), " ")
        }

        private fun isAllowed(points: IntArray, at: Int): Boolean {
            val point = points[at]
            return when (Character.getType(point).toByte()) {
                // Real Korean is put together by NFKC. What stays apart is for building letters, some of it invisible.
                Character.UPPERCASE_LETTER, Character.LOWERCASE_LETTER, Character.TITLECASE_LETTER, Character.MODIFIER_LETTER,
                Character.OTHER_LETTER -> Character.UnicodeBlock.of(point) !in LOOSE_KOREAN
                Character.DECIMAL_DIGIT_NUMBER -> true
                // Vowel signs as in Hindi or Thai belong to a script and follow a letter. Marks that fit anywhere, such as
                // variation selectors, belong to none; European accents are part of their letter after NFKC.
                // Thai needs two of them in a row, Hindi three; more would pile up over the address above.
                Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK -> {
                    val letter = (at downTo 0).firstOrNull { !isMark(points[it]) }
                    letter != null && at - letter <= MOST_MARKS && Character.isLetter(points[letter]) &&
                        Character.UnicodeScript.of(point) != Character.UnicodeScript.INHERITED
                }
                else -> point < Char.MAX_VALUE.code && point.toChar() in HARMLESS
            }
        }

        private fun isMark(point: Int): Boolean = Character.getType(point).toByte().let {
            it == Character.NON_SPACING_MARK || it == Character.COMBINING_SPACING_MARK
        }

        private val LOOSE_KOREAN = setOf(Character.UnicodeBlock.HANGUL_JAMO, Character.UnicodeBlock.HANGUL_JAMO_EXTENDED_A,
            Character.UnicodeBlock.HANGUL_JAMO_EXTENDED_B, Character.UnicodeBlock.HANGUL_COMPATIBILITY_JAMO)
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
internal fun LazyListScope.pairAgainItems(ended: List<CompanionDevice>, onPairAgain: (String) -> Unit, modifier: Modifier = Modifier) {
    items(ended, key = { "pair-${it.id}" }) { device ->
        Box(modifier) { PairAgainCard(device.name, PortalTrouble.PAIRING_ENDED) { onPairAgain(device.id) } }
    }
}
