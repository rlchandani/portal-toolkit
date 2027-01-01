/*
 * Copyright (c) 2026 Starbright Lab.
 *
 * This source code is licensed under the MIT license found in the
 * LICENSE file in the root directory of this source tree.
 */
package com.portalinstaller.data.companion

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.util.Log
import java.net.Inet4Address
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

/** Tells when this phone joins another Wi-Fi, joins one again, or gets another address there. */
internal object HomeNetwork {
    /** Something that is different after each change; null without Wi-Fi. Listens only while it is collected. */
    fun changes(context: Context): Flow<String?> = callbackFlow<String?> {
        val manager = context.applicationContext.getSystemService(ConnectivityManager::class.java)
        if (manager == null) { close(); return@callbackFlow }
        val callback = object : ConnectivityManager.NetworkCallback() {
            private var latest: Network? = null
            override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) {
                val addresses = properties.linkAddresses.map { it.address }.filterIsInstance<Inet4Address>()
                    .mapNotNull { it.hostAddress }.sorted()
                if (addresses.isEmpty()) return
                latest = network
                trySend("$network $addresses")
            }
            // Between two networks the old one may be reported lost after the new one is there.
            override fun onLost(network: Network) { if (network == latest) { latest = null; trySend(null) } }
        }
        val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
        try { manager.registerNetworkCallback(request, callback) }
        catch (error: RuntimeException) {
            // Android allows each app a limited number of these. Without it the search still has its own rhythm.
            Log.w("PortalNetwork", "not told about Wi-Fi changes: ${error.javaClass.simpleName}")
            close()
            return@callbackFlow
        }
        awaitClose { manager.unregisterNetworkCallback(callback) }
    }.distinctUntilChanged()
}
