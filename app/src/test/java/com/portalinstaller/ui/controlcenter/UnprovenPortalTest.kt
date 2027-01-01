/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.ui.controlcenter

import com.portalinstaller.data.companion.PortalGate.Reason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UnprovenPortalTest {
    @Test fun itSaysWhatHappenedWhatIsNormalAndWhereTheCodeIs() {
        for (reason in Reason.entries) {
            val text = UnprovenPortal.text("Kitchen", "192.168.1.20:8723", reason)
            assertTrue(text, "Kitchen" in text && "Away from home" in text && "Not now" in text && "on the Portal’s own screen" in text)
            assertEquals("only this one comes back by itself", reason == Reason.NOT_PROVEN, "works again at home" in text)
            assertEquals(reason != Reason.NOT_PROVEN, "only until this phone leaves the Wi-Fi" in text)
        }
        assertTrue("the way out of asking each time", "192.168" in UnprovenPortal.text("Kitchen", "portal.local:8723", Reason.ADDRESS))
        assertTrue("an update comes first", UnprovenPortal.text("Kitchen", "192.168.1.20:8723", Reason.NEEDS_UPDATE).startsWith("Kitchen needs an update."))
    }
}
