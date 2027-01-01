/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.ui.controlcenter

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.portalinstaller.data.companion.PortalGate

/** Words for a Portal this app can't be sure of (pure, JVM-tested). */
internal object UnprovenPortal {
    const val AGAIN = "Pair again"
    const val LATER = "Not now"
    private const val NOT_HOME = "Away from home, choose Not now."

    fun title(name: String) = "Is this your $name?"

    fun text(name: String, address: String, reason: PortalGate.Reason): String = when (reason) {
        PortalGate.Reason.NOT_PROVEN -> "This app can’t be sure that $address is your $name, so it sends nothing there. Away from home this is normal: " +
            "choose Not now, and it works again at home. If you are at home, pair it again. The code is on the Portal’s own screen."
        // These two don't come back by themselves: Android doesn't tell whether a Wi-Fi is the one from before.
        PortalGate.Reason.NEEDS_UPDATE -> "$name needs an update. With Hearthpane 1.424 or newer, this app can check that it is yours. " +
            "Until then it works only until this phone leaves the Wi-Fi where you paired it. At home you can pair it again for now. " +
            "The code is on the Portal’s own screen. $NOT_HOME"
        PortalGate.Reason.ADDRESS -> "$name is saved as $address. This app can’t check an address of this kind, so it works only until this phone leaves the " +
            "Wi-Fi where you paired it. At home, pair it again with the address that starts with 192.168 or 10: that one can be checked. " +
            "Address and code are on the Portal’s own screen. $NOT_HOME"
    }
}

/** Says it once for each network. [portalOf]: id and name of the saved Portal by [PortalGate.keyOf]. */
@Composable
internal fun UnprovenPortalQuestion(gate: PortalGate = PortalGate.shared, onPairAgain: (String) -> Unit, portalOf: (String) -> Pair<String, String>?) {
    val questions by gate.questions.collectAsStateWithLifecycle()
    // One that was paired again or forgotten meanwhile has nobody to ask about.
    val (question, portal) = questions.firstNotNullOfOrNull { question -> portalOf(question.key)?.let { question to it } } ?: return
    AlertDialog(onDismissRequest = { gate.dismiss(question) },
        title = { Text(UnprovenPortal.title(portal.second)) },
        text = { Text(UnprovenPortal.text(portal.second, "${question.host}:${question.port}", question.reason)) },
        confirmButton = { TextButton(onClick = { gate.dismiss(question); onPairAgain(portal.first) }) { Text(UnprovenPortal.AGAIN) } },
        dismissButton = { TextButton(onClick = { gate.dismiss(question) }) { Text(UnprovenPortal.LATER) } })
}
