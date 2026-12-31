package com.portalinstaller

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.portalinstaller.data.AppContainer
import com.portalinstaller.data.calls.PhoneCalls
import com.portalinstaller.data.calls.PhonePhase
import com.portalinstaller.data.store.ThemeMode
import com.portalinstaller.ui.calls.PhoneCallActivity
import com.portalinstaller.ui.controlcenter.ControlCenterScreen
import com.portalinstaller.ui.controlcenter.NoticeLaunch
import com.portalinstaller.ui.theme.PortalTheme
import com.portalinstaller.update.AppUpdater
import com.portalinstaller.util.AppLanguageManager

class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        AppLanguageManager.applySavedLanguage(this)
        super.onCreate(savedInstanceState)
        com.portalinstaller.ui.controlcenter.RemoteLaunch.accept(intent)
        if (savedInstanceState == null) {
            AppUpdater.onAppOpened(this)
            // Not after a restore: Android then repeats an intent whose page was opened long ago.
            NoticeLaunch.accept(intent)
            acceptUpdateIntent(intent)
        }
        val settingsStore = AppContainer.from(this).settingsStore
        setContent {
            val themeMode by settingsStore.themeMode.collectAsStateWithLifecycle(
                initialValue = ThemeMode.SYSTEM
            )
            val useDynamicColor by settingsStore.useDynamicColor.collectAsStateWithLifecycle(
                initialValue = false
            )
            PortalTheme(themeMode = themeMode, dynamicColor = useDynamicColor) {
                ControlCenterScreen()
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        com.portalinstaller.ui.controlcenter.RemoteLaunch.accept(intent)
        NoticeLaunch.accept(intent)
        acceptUpdateIntent(intent)
        keepCallInFront()
    }

    override fun onResume() {
        super.onResume()
        AppUpdater.resumeIfAllowed(this)
    }

    /**
     * Coming to the front for a notice closes the pages above this one, also the call screen. A running call has no other
     * way back to it, so it opens again; the notice's page waits underneath. A call that only rings keeps its own notice.
     */
    private fun keepCallInFront() {
        val call = PhoneCalls.state.value.call ?: return
        if (call.phase != PhonePhase.RINGING_IN) PhoneCallActivity.open(this)
    }

    /** The "Update" action on the update notification. */
    private fun acceptUpdateIntent(intent: android.content.Intent?) {
        if (intent?.action != AppUpdater.ACTION_UPDATE) return
        intent.action = null
        AppUpdater.start(this)
    }
}
