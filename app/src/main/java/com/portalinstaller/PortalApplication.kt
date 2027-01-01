package com.portalinstaller

import android.app.Application
import com.portalinstaller.data.AppContainer

/**
 * Application subclass care deține [AppContainer]-ul partajat pe toată durata
 * de viață a procesului. Înregistrată în AndroidManifest ca `android:name`.
 */
class PortalApplication : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        // First: every client that asks a Portal is built with it.
        com.portalinstaller.data.companion.PhoneForPortals.install(this)
        container = AppContainer(this)
        val started = System.currentTimeMillis()
        kotlin.concurrent.thread(isDaemon = true, name = "photo-leftovers") {
            com.portalinstaller.data.companion.HeicPhotos.removeLeftovers(cacheDir, before = started)
        }
        com.portalinstaller.data.calls.PhoneCalls.install(this)
        // Calling 2b: background ringing comes back with the app if the owner turned it on.
        if (com.portalinstaller.data.calls.CallStandby.load(this)) com.portalinstaller.data.calls.CallStandbyService.start(this)
    }
}
