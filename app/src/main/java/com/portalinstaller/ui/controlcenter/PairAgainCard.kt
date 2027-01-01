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
        private const val MOST_MARKS = 3
        private const val MOST_NUMBERS = 2
        private const val WORD_LENGTH = 3
        private const val SIGNS = " '’-&()[]/#+,_"

        /** Those with a name first, so that the others can't push them out. */
        fun of(found: List<DiscoveredPortal>): List<OfferedPortal> =
            found.map { OfferedPortal(PortalAddress.short(it.endpoint), cleanName(it.name), it.endpoint) }
                .sortedBy { it.name == null }.take(MOST)

        /**
         * The name on one short line, or null when it isn't plain: the address is offered then. Anybody on the Wi-Fi can announce any name, so
         * one that could pass for an address must not stand beside the real one. One rule decides, without exceptions: cut at everything that is
         * no letter or digit and wherever the script changes, **fewer than three pieces may read as a number, and one has to be a real word.**
         * An address has four. Before that, signs that are invisible or pose as others are refused, and so are words of two scripts.
         */
        fun cleanName(raw: String): String? {
            val points = Normalizer.normalize(raw, Normalizer.Form.NFKC).trim(' ').codePoints().toArray()
            if (points.indices.any { !isAllowed(points, it) } || !hasOneScriptPerWord(points)) return null
            // For the numbers an accent is a cut too: a dot below a letter passes for the dot of an address.
            val numbers = pieces(Normalizer.normalize(raw, Normalizer.Form.NFKD).codePoints().toArray(), cutAtMarks = true).count(::readsAsNumber)
            if (points.count { Character.isDigit(it) } > MOST_DIGITS || numbers > MOST_NUMBERS || pieces(points, cutAtMarks = false).none(::isWord)) return null
            val line = if (points.size <= NAME_LENGTH) String(points, 0, points.size) else String(points, 0, NAME_LENGTH - 1).trim() + "…"
            return line.replace(Regex(" +"), " ")
        }

        /** Letters and digits without what is between them. Plain digits and the few shared letters go with the script they stand in. */
        private fun pieces(points: IntArray, cutAtMarks: Boolean): List<List<Int>> {
            val pieces = mutableListOf<List<Int>>()
            var piece = emptyList<Int>()
            var script: Any? = null
            for (point in points) {
                val own = if (Character.isLetter(point)) scriptOf(point) else foreignDigits(point)
                if (!Character.isLetterOrDigit(point) && (cutAtMarks || !isMark(point)) || own != null && script != null && own != script) {
                    pieces += piece
                    piece = emptyList()
                    script = null
                }
                if (Character.isLetterOrDigit(point)) piece = piece + point
                script = own ?: script
            }
            return (pieces + listOf(piece)).filter { it.isNotEmpty() }
        }

        private fun readsAsNumber(piece: List<Int>): Boolean = piece.all { Character.isDigit(it) || isOneOf(it, DIGIT_LOOKALIKES) }

        private fun isWord(piece: List<Int>): Boolean {
            val letters = piece.filter { Character.isLetter(it) }
            return !readsAsNumber(piece) && letters.size >= (if (letters.any { scriptOf(it) in SHORT_WORD_SCRIPTS }) 1 else WORD_LENGTH)
        }

        /** The zero of digits other than 0 to 9, such as the Arabic ones: they are a script of their own. */
        private fun foreignDigits(point: Int): Int? =
            if (Character.isDigit(point) && point > '9'.code) point - Character.digit(point, 10) else null

        /** Null for the few letters that several scripts share. */
        private fun scriptOf(point: Int): Script? = Script.of(point).takeUnless { it == Script.COMMON || it == Script.INHERITED }

        private fun isAllowed(points: IntArray, at: Int): Boolean {
            val point = points[at]
            return when (Character.getType(point).toByte()) {
                Character.UPPERCASE_LETTER, Character.LOWERCASE_LETTER, Character.TITLECASE_LETTER -> true
                // Real Korean is put together by NFKC. What stays apart is for building letters, some of it invisible.
                // Latin "letters" without upper or lower case are signs: U+A78F is a dot, U+01C3 an exclamation mark.
                Character.MODIFIER_LETTER, Character.OTHER_LETTER -> Character.UnicodeBlock.of(point) !in LOOSE_KOREAN &&
                    (scriptOf(point) != null && scriptOf(point) != Script.LATIN || point == LONG_SOUND || point in LETTER_APOSTROPHES ||
                        point == ARABIC_STRETCH && isIn(points, at - 1, Script.ARABIC))
                Character.DECIMAL_DIGIT_NUMBER -> true
                // Vowel signs as in Hindi or Thai belong to a script and follow a letter. Marks that fit anywhere, such as
                // variation selectors, belong to none; European accents are part of their letter after NFKC.
                // Thai needs two of them in a row, Hindi three; more would pile up over the address above.
                Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK -> {
                    val letter = (at downTo 0).firstOrNull { !isMark(points[it]) }
                    letter != null && at - letter <= MOST_MARKS && Character.isLetter(points[letter]) && point !in INVISIBLE_KHMER &&
                        (scriptOf(point) != null || point in ARABIC_VOWELS && isIn(points, letter, Script.ARABIC))
                }
                else -> when (point) {
                    // "St. John", but not "kitchen.local" or "1.2"
                    '.'.code -> at > 0 && Character.isLetter(points[at - 1]) && (at == points.lastIndex || points[at + 1] == ' '.code)
                    // Parts of a word: the joiner inside Persian words, the dot between Japanese ones.
                    ZERO_WIDTH_NON_JOINER -> isIn(points, at - 1, Script.ARABIC) && isIn(points, at + 1, Script.ARABIC)
                    KATAKANA_DOT -> isJapanese(points, at - 1) && isJapanese(points, at + 1)
                    else -> isOneOf(point, SIGNS)
                }
            }
        }

        private fun isOneOf(point: Int, chars: String): Boolean = chars.any { it.code == point }
        private fun isIn(points: IntArray, at: Int, script: Script): Boolean = at in points.indices && Script.of(points[at]) == script
        private fun isJapanese(points: IntArray, at: Int): Boolean =
            at in points.indices && (points[at] == LONG_SOUND || Script.of(points[at]) in setOf(Script.HIRAGANA, Script.KATAKANA, Script.HAN))

        /**
         * "Кухня TV" has two scripts, "Kіtchen" with one Cyrillic letter has two in one word: there a letter poses as another. A mark counts
         * with its word, or one of another script would pose as a colon after a Latin letter.
         */
        private fun hasOneScriptPerWord(points: IntArray): Boolean {
            val words = points.joinToString("") { if (isInWord(it)) String(Character.toChars(it)) else " " }.split(' ')
            return words.all { word ->
                val scripts = word.codePoints().toArray().filter { Character.isLetter(it) || isMark(it) }.mapNotNull { scriptOf(it) }.toSet()
                scripts.size <= 1 && COMMON_SCRIPTS.containsAll(scripts) || FAR_EAST.any { it.containsAll(scripts) }
            }
        }

        /** "Kid's" is one word. */
        private fun isInWord(point: Int): Boolean = Character.isLetterOrDigit(point) || isMark(point) || isOneOf(point, "'’") || point == ZERO_WIDTH_NON_JOINER

        private fun isMark(point: Int): Boolean = Character.getType(point).toByte().let {
            it == Character.NON_SPACING_MARK || it == Character.COMBINING_SPACING_MARK
        }

        /** Latin, then Cyrillic, Greek, Armenian, Hebrew and Arabic. */
        private const val DIGIT_LOOKALIKES = "OoQDlIiZzSsGgbBq\u00D8\u00F8\u0131\u0142" + "\u041E\u043E\u0417\u0437\u0431\u0412\u0406\u0456\u0405\u0455\u0427\u0447" +
            "\u039F\u03BF\u0399\u03B9" + "\u0555\u0585" + "\u05D5\u05DF\u05E1" + "\u0627\u0647"
        private const val ZERO_WIDTH_NON_JOINER = 0x200C
        private const val KATAKANA_DOT = 0x30FB
        private const val LONG_SOUND = 0x30FC
        private const val ARABIC_STRETCH = 0x0640
        /** As in Hawaiian and Ukrainian names. */
        private val LETTER_APOSTROPHES = 0x02BB..0x02BC
        private val ARABIC_VOWELS = 0x064B..0x0652
        private val INVISIBLE_KHMER = 0x17B4..0x17B5

        private val COMMON_SCRIPTS = setOf(
            Script.LATIN, Script.GREEK, Script.CYRILLIC, Script.ARMENIAN, Script.GEORGIAN, Script.HEBREW, Script.ARABIC, Script.DEVANAGARI,
            Script.BENGALI, Script.GURMUKHI, Script.GUJARATI, Script.ORIYA, Script.TAMIL, Script.TELUGU, Script.KANNADA, Script.MALAYALAM,
            Script.SINHALA, Script.THAI, Script.LAO, Script.MYANMAR, Script.KHMER, Script.ETHIOPIC, Script.HAN, Script.HIRAGANA, Script.KATAKANA,
            Script.HANGUL)
        /** Written side by side every day, also with Latin letters: "和室A". */
        private val FAR_EAST = listOf(setOf(Script.HAN, Script.HIRAGANA, Script.KATAKANA, Script.LATIN), setOf(Script.HAN, Script.HANGUL, Script.LATIN))
        /** Written without spaces, or a whole syllable to a sign: one letter can be a room. */
        private val SHORT_WORD_SCRIPTS = setOf(Script.HAN, Script.HIRAGANA, Script.KATAKANA, Script.HANGUL, Script.THAI, Script.LAO, Script.KHMER, Script.MYANMAR)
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
