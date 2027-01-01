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
import java.lang.Character.UnicodeScript as Script
import java.text.Normalizer
import java.util.Locale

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
        private const val MOST_MARKS = 3
        private const val MOST_NUMBERS = 2
        private const val WORD_LENGTH = 3
        private const val SHORT_LENGTH = 3
        private const val MOST_SHORT = 2

        /** Those with a name first, so that the others can't push them out. */
        fun of(found: List<DiscoveredPortal>): List<OfferedPortal> =
            found.map { OfferedPortal(PortalAddress.short(it.endpoint), cleanName(it.name), it.endpoint) }
                .sortedBy { it.name == null }.take(MOST)

        /**
         * The name on one short line, or null: then the address is offered. Anybody on the Wi-Fi can announce any name, so one that could pass
         * for an address must not stand beside the real one. Only two kinds of names are shown, everything else is not:
         * - **Latin**: the letters, digits and signs listed below; at most two pieces may pass for a number, and one has to be a real word.
         * - **Another script**: nothing but letters of that one script and spaces, under the same rule, and at most two pieces of three
         *   letters or fewer: several short ones can look like numbers.
         * This is on purpose a list of what is allowed. What merely looks like something else can't be listed: don't add exceptions here.
         * What a review may still find in this function is accepted as low, because the real address stands beside every name and pairing
         * needs the key.
         */
        fun cleanName(raw: String): String? {
            val name = Normalizer.normalize(raw, Normalizer.Form.NFKC).replace('’', '\'').trim(' ')
            val points = name.codePoints().toArray()
            val scripts = if (points.indices.all { isLatin(points, it) }) setOf(Script.LATIN)
                else OTHER_SCRIPTS.firstOrNull { scripts -> points.indices.all { isOf(scripts, points, it) } } ?: return null
            val shortWords = scripts.any { it in SHORT_WORD_SCRIPTS }
            val pieces = name.split(BETWEEN_PIECES)
            val numbers = pieces.count { it.isNotEmpty() && (it.any(Char::isDigit) || isDigitLike(it) || !shortWords && letters(it) == 1) }
            val hasWord = pieces.any { letters(it) >= (if (shortWords) 1 else WORD_LENGTH) && !isDigitLike(it) }
            val short = if (Script.LATIN in scripts) 0 else pieces.count { letters(it) in 1..SHORT_LENGTH }
            if (name.count(Char::isDigit) > MOST_DIGITS || numbers > MOST_NUMBERS || short > MOST_SHORT || !hasWord) return null
            val line = if (points.size <= NAME_LENGTH) name else String(points, 0, NAME_LENGTH - 1).trim() + "…"
            return line.replace(Regex(" +"), " ")
        }

        private fun isLatin(points: IntArray, at: Int): Boolean = when (val point = points[at]) {
            in 'a'.code..'z'.code, in 'A'.code..'Z'.code, in '0'.code..'9'.code -> true
            // "St. John", but not "kitchen.local" or "1.2"
            '.'.code -> at > 0 && Character.isLetter(points[at - 1]) && (at == points.lastIndex || points[at + 1] == ' '.code)
            else -> (LATIN_SIGNS + ACCENTED + ACCENTED_CAPITALS).any { it.code == point }
        }

        /** A letter of [scripts], a space, or a vowel sign of theirs as in Hindi or Thai: three on a letter at most, more would pile up over the line above. */
        private fun isOf(scripts: Set<Script>, points: IntArray, at: Int): Boolean {
            val point = points[at]
            if (point == ' '.code || point == LONG_SOUND && Script.KATAKANA in scripts) return true
            if (Script.of(point) !in scripts || point in INVISIBLE_KHMER || Character.UnicodeBlock.of(point) in LOOSE_KOREAN) return false
            if (!isMark(point)) return Character.isLetter(point)
            val letter = (at downTo 0).firstOrNull { !isMark(points[it]) } ?: return false
            return at - letter <= MOST_MARKS && Character.isLetter(points[letter])
        }

        private fun letters(piece: String): Int = piece.codePoints().filter { Character.isLetter(it) }.count().toInt()

        /** Nothing but digits and letters that pass for one, with or without an accent. */
        private fun isDigitLike(piece: String): Boolean = Normalizer.normalize(piece, Normalizer.Form.NFD).codePoints().toArray()
            .all { point -> Character.isDigit(point) || isMark(point) || DIGIT_LOOKALIKES.any { it.code == point } }

        private fun isMark(point: Int): Boolean = Character.getType(point).toByte().let {
            it == Character.NON_SPACING_MARK || it == Character.COMBINING_SPACING_MARK
        }

        private const val LATIN_SIGNS = " ,&'-()/+"
        /** Western and Central European languages: no others. */
        private const val ACCENTED = "àáâãäåæçèéêëìíîïðñòóôõöøùúûüýþÿßœšžąćęłńśźżčďěňřťůľĺŕőűășțşţđ"
        private val ACCENTED_CAPITALS = ACCENTED.replace("ß", "").uppercase(Locale.ROOT)
        private const val DIGIT_LOOKALIKES = "OoQDlIiZzSsGgbBqØøłŁđĐÐß"
        private val BETWEEN_PIECES = Regex("[^\\p{L}\\p{M}\\p{Nd}]+")

        /** Each alone; Japanese is written with three. */
        private val OTHER_SCRIPTS = listOf(setOf(Script.HAN, Script.HIRAGANA, Script.KATAKANA)) + listOf(
            Script.HANGUL, Script.GREEK, Script.CYRILLIC, Script.ARMENIAN, Script.GEORGIAN, Script.HEBREW, Script.ARABIC, Script.DEVANAGARI,
            Script.BENGALI, Script.GURMUKHI, Script.GUJARATI, Script.ORIYA, Script.TAMIL, Script.TELUGU, Script.KANNADA, Script.MALAYALAM,
            Script.SINHALA, Script.THAI, Script.LAO, Script.MYANMAR, Script.KHMER, Script.ETHIOPIC).map { setOf(it) }
        /** Written without spaces, or a whole syllable to a sign: one letter can be a room. */
        private val SHORT_WORD_SCRIPTS = setOf(Script.HAN, Script.HIRAGANA, Script.KATAKANA, Script.HANGUL, Script.THAI, Script.LAO, Script.KHMER, Script.MYANMAR)
        /** The line in "ルーム" belongs to no script by itself. */
        private const val LONG_SOUND = 0x30FC
        private val INVISIBLE_KHMER = 0x17B4..0x17B5
        /** Real Korean is put together by NFKC. What stays apart is for building letters, some of it invisible. */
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
