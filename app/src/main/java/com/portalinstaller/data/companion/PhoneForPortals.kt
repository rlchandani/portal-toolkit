/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.companion

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.portalinstaller.data.calls.PhoneCalls
import java.net.Inet4Address
import java.util.UUID

/** [PortalGate]'s view of this phone. */
internal class PhoneForPortals(context: Context) : PortalGate.Phone {
    private val manager = context.applicationContext.getSystemService(ConnectivityManager::class.java)

    /** Android numbers its networks anew after each start of the phone. Without that count, nothing is the same network after this process. */
    private val boot: String = try { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT).toString() }
        catch (_: Settings.SettingNotFoundException) { UUID.randomUUID().toString() }

    override fun link(): PortalGate.Link? = try {
        manager?.activeNetwork?.let { network ->
            val own = manager.getLinkProperties(network)?.linkAddresses?.mapNotNull { (it.address as? Inet4Address)?.hostAddress }?.sorted().orEmpty()
            PortalGate.Link("$boot-${network.networkHandle} $own", network::bindSocket)
        }
    } catch (error: RuntimeException) {
        Log.w(TAG, "no network to use: ${error.javaClass.simpleName}")
        null
    }

    override val inUse: Boolean
        get() = ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) || PhoneCalls.state.value.call != null

    /** Hashes and places only, see [PortalGate.keyOf]. */
    class SavedMemory(context: Context) : PortalGate.Memory {
        private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        @Synchronized override fun contains(key: String) = key in prefs.getStringSet(KEY, emptySet()).orEmpty()
        /** Written at once: forgotten, it would count as an older Portal again. Never called on the main thread. */
        @SuppressLint("ApplySharedPref")
        @Synchronized override fun add(key: String) {
            val before = prefs.getStringSet(KEY, emptySet()).orEmpty()
            if (key !in before) prefs.edit().putStringSet(KEY, before + key).remove(PAIRED_AT + key).commit()
        }
        override fun pairedAt(key: String): String? = prefs.getString(PAIRED_AT + key, null)
        @SuppressLint("ApplySharedPref")
        override fun setPairedAt(key: String, place: String) { prefs.edit().putString(PAIRED_AT + key, place).commit() }
    }

    companion object {
        private const val TAG = "PortalGate"
        private const val PREFS = "portal_proofs"
        private const val KEY = "proven"
        private const val PAIRED_AT = "paired_at_"

        /** Before anything else asks a Portal. */
        fun install(context: Context) {
            val gate = PortalGate(PhoneForPortals(context), SavedMemory(context), SystemClock::elapsedRealtime)
            PortalGate.install(gate)
            ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) = gate.appOpened()
            })
        }
    }
}
