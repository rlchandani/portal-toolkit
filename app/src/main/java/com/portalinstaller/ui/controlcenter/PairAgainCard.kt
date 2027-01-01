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
        /** As in "Kids/Guest" or "Bedroom #2". Between two numbers they are not enough: "2,87" can be read as a part of an address. */
        private const val ALSO_IN_NAMES = "/#+,_"

        /** Those with a name first, so that the others can't push them out. */
        fun of(found: List<DiscoveredPortal>): List<OfferedPortal> =
            found.map { OfferedPortal(PortalAddress.short(it.endpoint), cleanName(it.name), it.endpoint) }
                .sortedBy { it.name == null }.take(MOST)

        /**
         * One short line of letters, digits, spaces and a few harmless marks, in any common language; null for everything else. An
         * address needs more numbers than a room name may have, whatever stands between them. And however it is disguised, it is four
         * short groups in a row: a name of that shape is never shown ([looksLikeGroups]), so no list of lookalike signs has to be complete.
         */
        fun cleanName(raw: String): String? {
            val points = Normalizer.normalize(raw, Normalizer.Form.NFKC).trim(' ').codePoints().toArray()
            if (points.none { Character.isLetterOrDigit(it) } || points.indices.any { !isAllowed(points, it) }) return null
            val digits = points.indices.filter { Character.isDigit(points[it]) }
            val numbers = digits.count { it == 0 || !Character.isDigit(points[it - 1]) }
            if (digits.size > MOST_DIGITS || numbers > MOST_NUMBERS) return null
            // "2" and "87" joined by a letter that looks like a colon or a dot.
            if (numbers > 1 && (digits.first()..digits.last()).none { isOneOf(points[it], HARMLESS) }) return null
            if (!hasOneScriptPerWord(points) || looksLikeGroups(points) || readsAsNumbers(points)) return null
            val line = if (points.size <= NAME_LENGTH) String(points, 0, points.size) else String(points, 0, NAME_LENGTH - 1).trim() + "…"
            return line.replace(Regex(" +"), " ")
        }

        private fun isAllowed(points: IntArray, at: Int): Boolean {
            val point = points[at]
            return when (Character.getType(point).toByte()) {
                // Real Korean is put together by NFKC. What stays apart is for building letters, some of it invisible.
                Character.UPPERCASE_LETTER, Character.LOWERCASE_LETTER, Character.TITLECASE_LETTER -> true
                // Latin "letters" without upper or lower case are signs: U+A78F is a dot, U+01C3 an exclamation mark.
                Character.MODIFIER_LETTER, Character.OTHER_LETTER -> Character.UnicodeBlock.of(point) !in LOOSE_KOREAN &&
                    (Script.of(point) !in setOf(Script.LATIN, Script.COMMON, Script.INHERITED) || point == LONG_SOUND || point in LETTER_APOSTROPHES ||
                        point == ARABIC_STRETCH && isIn(points, at - 1, Script.ARABIC))
                Character.DECIMAL_DIGIT_NUMBER -> true
                // Vowel signs as in Hindi or Thai belong to a script and follow a letter. Marks that fit anywhere, such as
                // variation selectors, belong to none; European accents are part of their letter after NFKC.
                // Thai needs two of them in a row, Hindi three; more would pile up over the address above.
                Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK -> {
                    val letter = (at downTo 0).firstOrNull { !isMark(points[it]) }
                    letter != null && at - letter <= MOST_MARKS && Character.isLetter(points[letter]) && point !in INVISIBLE_KHMER &&
                        (Script.of(point) != Script.INHERITED ||
                            point in ARABIC_VOWELS && isIn(points, letter, Script.ARABIC))
                }
                else -> when (point) {
                    // "St. John", "1st fl." but never "kitchen.local" or "1.2"
                    '.'.code -> isLetter(points, at - 1) && (at == points.lastIndex || points[at + 1] == ' '.code)
                    // Parts of a word: the joiner inside Persian words, the dot between Japanese ones.
                    ZERO_WIDTH_NON_JOINER -> isIn(points, at - 1, Script.ARABIC) && isIn(points, at + 1, Script.ARABIC)
                    KATAKANA_DOT -> isJapanese(points, at - 1) && isJapanese(points, at + 1)
                    else -> isOneOf(point, HARMLESS) || isOneOf(point, ALSO_IN_NAMES)
                }
            }
        }

        private fun isOneOf(point: Int, chars: String): Boolean = chars.any { it.code == point }
        private fun isLetter(points: IntArray, at: Int): Boolean = at in points.indices && Character.isLetter(points[at])
        private fun isIn(points: IntArray, at: Int, script: Script): Boolean =
            at in points.indices && Script.of(points[at]) == script

        private fun isJapanese(points: IntArray, at: Int): Boolean =
            at in points.indices && (points[at] == LONG_SOUND || Script.of(points[at]) in setOf(Script.HIRAGANA, Script.KATAKANA, Script.HAN))

        /**
         * "Кухня TV" has two scripts, "Kіtchen" with one Cyrillic letter has two in one word: there a letter poses as another. A mark counts
         * with its word, or one of another script would pose as a colon after a Latin letter.
         */
        private fun hasOneScriptPerWord(points: IntArray): Boolean {
            val words = points.joinToString("") { if (isInWord(it)) String(Character.toChars(it)) else " " }.split(' ')
            return words.all { word ->
                val scripts = word.codePoints().toArray().filter { Character.isLetter(it) || isMark(it) }.map { Script.of(it) }.toSet() -
                    setOf(Script.COMMON, Script.INHERITED)
                scripts.size <= 1 && COMMON_SCRIPTS.containsAll(scripts) || FAR_EAST.any { it.containsAll(scripts) }
            }
        }

        /**
         * Whether it has the shape of an address, whichever letters stand for its digits and whatever for its dots: four short groups in
         * a row, or three that more than a space divides.
         */
        private fun looksLikeGroups(points: IntArray): Boolean {
            var short = 0
            var closely = 0
            var at = 0
            while (at < points.size) {
                val between = at
                while (at < points.size && !isInWord(points[at])) at++
                val divider = points.slice(between until at)
                val start = at
                while (at < points.size && isInWord(points[at])) at++
                val group = points.slice(start until at).filter { Character.isLetterOrDigit(it) }
                if (group.isEmpty()) continue
                // Korean words are short by nature, and none of their letters looks like a digit.
                val isShort = group.size <= SHORT_GROUP && !group.all { Script.of(it) == Script.HANGUL }
                // A full stop is allowed before a space only: "Mr. & Mrs. Fox".
                val byMore = divider.any { it != ' '.code && it != '.'.code }
                closely = if (!isShort) 0 else if (byMore && short > 0) closely + 1 else 1
                short = if (isShort) short + 1 else 0
                if (short > 3 || closely > 2) return true
            }
            return false
        }

        /**
         * Four short groups of ASCII that all read as numbers, whatever is between them: also a letter that looks like a dot, as in
         * "lgZ丶lGB丶l丶ZO". The s of "Bob's" is no group of its own.
         */
        private fun readsAsNumbers(points: IntArray): Boolean =
            String(points, 0, points.size).replace(OWNERS_S, " ")
                .map { if (it.code < 128 && it.isLetterOrDigit()) it else ' ' }.joinToString("").split(' ')
                .count { group -> group.length in 1..SHORT_GROUP && group.all { it.isDigit() || it in DIGIT_LOOKALIKES } } > 3

        /** "Kid's" is one word. */
        private fun isInWord(point: Int): Boolean = Character.isLetterOrDigit(point) || isMark(point) || isOneOf(point, "'’") || point == ZERO_WIDTH_NON_JOINER

        private fun isMark(point: Int): Boolean = Character.getType(point).toByte().let {
            it == Character.NON_SPACING_MARK || it == Character.COMBINING_SPACING_MARK
        }

        private const val ZERO_WIDTH_NON_JOINER = 0x200C
        private const val KATAKANA_DOT = 0x30FB
        private const val LONG_SOUND = 0x30FC
        private const val ARABIC_STRETCH = 0x0640
        /** As in Hawaiian and Ukrainian names. */
        private val LETTER_APOSTROPHES = 0x02BB..0x02BC
        /** Groups of an address have up to three digits. */
        private const val SHORT_GROUP = 3
        private const val DIGIT_LOOKALIKES = "OoQDlIiZzSsGgbBq"
        private val OWNERS_S = Regex("['’]s(?![A-Za-z0-9])")
        private val ARABIC_VOWELS = 0x064B..0x0652
        private val INVISIBLE_KHMER = 0x17B4..0x17B5

        private val COMMON_SCRIPTS = setOf(
            Script.LATIN, Script.GREEK, Script.CYRILLIC, Script.ARMENIAN, Script.GEORGIAN, Script.HEBREW, Script.ARABIC, Script.DEVANAGARI,
            Script.BENGALI, Script.GURMUKHI, Script.GUJARATI, Script.ORIYA, Script.TAMIL, Script.TELUGU, Script.KANNADA, Script.MALAYALAM,
            Script.SINHALA, Script.THAI, Script.LAO, Script.MYANMAR, Script.KHMER, Script.ETHIOPIC, Script.HAN, Script.HIRAGANA, Script.KATAKANA,
            Script.HANGUL)
        /** Written side by side every day, also with Latin letters: "和室A". */
        private val FAR_EAST = listOf(setOf(Script.HAN, Script.HIRAGANA, Script.KATAKANA, Script.LATIN), setOf(Script.HAN, Script.HANGUL, Script.LATIN))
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
