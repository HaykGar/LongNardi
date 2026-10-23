package com.haykg.nardi.upload

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities

/**
 * Calls [onAvailable] each time the device gets a usable network back (iOS
 * `NetworkMonitor`), so queued games are retried as soon as it is online. The
 * launch retry covers the state at start.
 */
class NetworkWatcher(context: Context, private val onAvailable: () -> Unit) {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private var registered = false
    private var online = true

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            val ok = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            if (ok && !online) onAvailable()
            online = ok
        }

        override fun onLost(network: Network) { online = false }
    }

    fun start() {
        if (registered || connectivity == null) return
        registered = runCatching { connectivity.registerDefaultNetworkCallback(callback) }.isSuccess
    }

    fun stop() {
        if (!registered) return
        runCatching { connectivity?.unregisterNetworkCallback(callback) }
        registered = false
    }
}
