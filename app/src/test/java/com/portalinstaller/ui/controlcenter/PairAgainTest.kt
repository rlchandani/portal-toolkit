/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.ui.controlcenter

import com.portalinstaller.data.companion.CompanionDevice
import com.portalinstaller.data.companion.DiscoveredPortal
import com.portalinstaller.data.companion.PortalTrouble
import com.portalinstaller.data.companion.PortalTroubles
import java.text.Normalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PairAgainTest {
    private val devices = listOf("a", "b", "c").map { CompanionDevice(it, it.uppercase(), "http://$it:8723") }

    @Test fun homeOffersTheOtherPortalsWhosePairingEnded() {
        val troubles = PortalTroubles(ended = setOf("a", "b", "forgotten"), otherKey = setOf("c"))
        assertEquals(listOf("b"), PairAgain.others(devices, "a", troubles).map { it.id })
        assertEquals(listOf("a", "b"), PairAgain.others(devices, null, troubles).map { it.id })
        assertTrue(PairAgain.others(devices, "a", PortalTroubles()).isEmpty())
    }

    @Test fun pairingAgainKeepsThePageAndANewPortalDoesNot() {
        for (page in CenterDetail.entries) {
            assertEquals(page, detailAfterPairing(page, again = true))
            assertEquals(CenterDetail.NONE, detailAfterPairing(page, again = false))
        }
    }

    @Test fun theAddressIsExplained() {
        val at = "http://192.168.1.30:8723"
        assertEquals("Looking for Kitchen…", PairAgain.addressHint("Kitchen", looking = true, proven = null, address = ""))
        assertEquals("Kitchen proved that it is at this address.", PairAgain.addressHint("Kitchen", false, at, at))
        for ((proven, typed) in listOf(null to "", null to at, at to "http://192.168.1.66:8723"))
            assertTrue(PairAgain.addressHint("Kitchen", false, proven, typed).startsWith("Enter the address that Kitchen shows"))
    }

    @Test fun roomNamesInEveryLanguageStayVisible() {
        val shown = listOf("Kitchen", "Küche", "Kid's room", "Kid’s room", "Büro 2", "Kit room (2)", "Mom & Dad", "Living-room [up]", "Room 1204", "Kitchen 2-87",
            "Zoë", "Kuche\u0308", "キッチン", "リビングルーム", "客厅", "거실", "방", "Кухня", "Κουζίνα", "المطبخ", "מטבח", "रसोई", "ห้องนั่งเล่น", "Phòng khách", "ｋｉｔｃｈｅｎ",
            "St. John room", "Guest rm. 2", "Kids/Guest", "Bedroom #2", "Mom + Dad", "Room_2", "Kitchen, upstairs", "Room 2b", "2nd floor 1b", "Floor2 Room3",
            "Apt 3B 2nd floor", "和室A", "寝室とトイレ", "안방A", "우리 집 큰 방", "リビング・キッチン", "子供・客間", "シャワー・トイレ", "佐々木", "آشپزخانه‌ها", "مَطْبَخ", "مـطبخ",
            "Ho\u02BBokipa", "Кухня TV", "TV гостиная", "סלון TV", "غرفة TV", "रसोई TV", "ห้องนอน TV", "My big TV den", "The Big TV", "Mr. & Mrs. Fox", "Bob's bed", "Son's",
            "Liz's big den", "My den", "Up on top", "غرفة٢", "Nhà bếp", "Nhà bà Ba", "Das Büro")
        for (name in shown) assertEquals(name, Normalizer.normalize(name, Normalizer.Form.NFKC), OfferedPortal.cleanName(name))
        assertEquals("Living room", OfferedPortal.cleanName("  Living   room "))
        val long = OfferedPortal.cleanName("Kitchen ".repeat(30))!!
        assertTrue(long.length <= 40 && long.endsWith("…"))
    }

    /** The price of a rule without exceptions: these are harmless, and offered by their address. */
    @Test fun harmlessNamesThatTheRuleHides() {
        for (name in listOf("Bob's big TV", "Bo's big sis", "GO BIG", "TV", "Bob", "Zoo", "Room 12345"))
            assertEquals(name, null, OfferedPortal.cleanName(name))
    }

    @Test fun threePiecesThatReadAsNumbersAreTooMany() {
        val between = mapOf("dot" to ".", "variation selector" to "\uFE0F", "grapheme joiner" to "\u034F", "Hangul filler" to "\u3164", "half-width filler" to "\uFFA0",
            "Jamo fillers" to "\u115F\u1160", "middle dot" to "·", "full-width dot" to "．", "ideographic stop" to "。", "one-dot leader" to "\u2024",
            "Lisu dot, a letter" to "\uA4F8", "Arabic zero, a digit" to "\u0660", "hyphen" to "-", "space" to " ", "bracket" to ")(", "combining dot" to "\u0323",
            "zero width" to "\u200B", "bidi" to "\u202E", "supplementary selector" to "\uDB40\uDD00", "letter" to "o", "Latin dot, a letter" to "\uA78F",
            "Chinese dot, a letter" to "\u4E36", "Korean letter" to "\uC774", "Katakana dot" to "\u30FB", "comma" to ",", "line" to "_", "stop and space" to ". ", "'s" to "'s ")
        for ((what, mark) in between) for (groups in listOf(listOf("192", "168", "1", "20"), listOf("l9Z", "lGB", "l", "ZO"), listOf("lgZ", "lGB", "l"), listOf("1O", "O", "O", "l")))
            for (room in listOf("", "Kitchen ", "客厅 "))
                assertEquals("$what $groups", null, OfferedPortal.cleanName(room + groups.joinToString(mark)).takeUnless { mark == "o" && groups[0] != "192" })
        for (name in listOf("lgZ\u4E36lGB\u4E36l's", "lgZ\u4E36lGB\u4E36l\u4E36T", "lgZ-lGB-\uC774-ZO", "lgZ. lGB. l", "lgZ. lGB. l. ZOB7", "l9Z\u30FBlGB\u30FBl\u30FBZO", "lO\u30FBO\u30FBO\u30FBS",
            "l9Z. lGB. l. ZO", "l9Z-l68-l-ZO", "1O,O,O,l", "1O_O_O_l", "1O. O. O. l", "1O'O'O'l", "1O's O's O's l", "１９２．１６８．１．２０", "192.168.1", "10-0-0-5", "1 2 3", "ab cd ef gh",
            "\u0417\u041E \u0431 \u0417 \u041E", "Kitchen \u0417\u041E \u0431 \u0417 \u041E", "Kitchen \u039F \u0399 \u039F", "Kitchen \u0627\u0647 \u0627 \u0647", "\u0627\u0647 \u0627 \u0647 \u0627"))
            assertEquals(name, null, OfferedPortal.cleanName(name))
    }

    @Test fun signsThatAreInvisibleOrPoseAsOthersAreRefused() {
        for (colon in listOf(":", "：", "\uFE55", "\u02D0", "\uA789", "\u2236", "\u05C3", "\uA4FD", "\uA4F8", "\uA78F"))
            assertEquals("U+%04X".format(colon[0].code), null, OfferedPortal.cleanName("Kitchen 2${colon}87"))
        assertEquals("marks piled up over the address", null, OfferedPortal.cleanName("\u0E01" + "\u0E49".repeat(4)))
        assertEquals("\u0E01" + "\u0E49".repeat(3), OfferedPortal.cleanName("\u0E01" + "\u0E49".repeat(3)))
        for (name in listOf("(\u0E49", "kitchen.local", "http://kitchen", "fe80::1", "Kitchen.2", "Room 2.", ". Kitchen", "St..", "Kit\uFE0Fchen", "Kit\u034Fchen", "Kit\u3164chen",
            "Kitchen\n192", "Kitchen\t2", "Kitchen \u2460\u00BD", "2\u0E31", "\u0E31", "", "   ", "\u200B", "___", "- -", "'", "K\u0456tchen", "\u13DEitchen", "Kit\uA4F8chen",
            "Kit\u200Cchen", "\u1780\u17B4", "Kit\u0652chen", "Kitchen\u0903", "Kitchen\u02D08723", "Kit\u0640chen", "Kit\u01C3chen", "Kit\u30FBchen", "Kitchen 2\uD800\uDC2087"))
            assertEquals(name, null, OfferedPortal.cleanName(name))
    }

    @Test fun aPortalWithoutAUsableNameIsOfferedByItsAddressAfterTheOthers() {
        val found = listOf(DiscoveredPortal("192.168.1.20", "http://192.168.1.66:8723"), DiscoveredPortal("Kitchen", "http://192.168.1.20:8723"))
        val offered = OfferedPortal.of(found)
        assertEquals(listOf("192.168.1.20:8723" to "Kitchen", "192.168.1.66:8723" to null), offered.map { it.address to it.name })
        assertEquals(listOf("calls itself “Kitchen”", "Its name can’t be shown"), offered.map { it.nameLine })
        val flood = List(20) { DiscoveredPortal("10.0.0.$it", "http://10.0.0.$it:8723") } + List(3) { DiscoveredPortal("Room $it", "http://10.0.1.$it:8723") }
        assertEquals(listOf("Room 0", "Room 1", "Room 2", null, null), OfferedPortal.of(flood).map { it.name })
    }

    @Test fun theTextNamesTheReasonAndTheWay() {
        assertEquals("Pair Kitchen again", PairAgain.title("Kitchen"))
        assertTrue(PairAgain.text(PortalTrouble.PAIRING_ENDED).startsWith("This phone's pairing ended."))
        assertTrue(PairAgain.text(PortalTrouble.KEY_DIFFERS).contains("household key"))
        for (t in listOf(PortalTrouble.PAIRING_ENDED, PortalTrouble.KEY_DIFFERS)) assertTrue(PairAgain.text(t).contains("Show pairing code"))
    }
}
