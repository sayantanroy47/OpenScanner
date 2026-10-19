// SPDX-License-Identifier: AGPL-3.0-or-later
package app.openscanner.feature.transfer.impl

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import app.openscanner.core.security.lan.LanAddress
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import java.util.concurrent.ConcurrentHashMap

/**
 * The phone's Wi-Fi address as it changes (FR-SND-016): an address while a Wi-Fi network with a usable IPv4 address is up, null
 * otherwise.
 *
 * It watches Wi-Fi networks rather than the default network, because a Wi-Fi with no internet (a router that is only a LAN, a
 * printer's own hotspot) is often not the default and is still exactly where a computer can reach the phone. The address is read
 * from the network's `LinkProperties` and chosen by [WifiAddresses].
 */
internal class WifiWatcher(private val context: Context) {
    fun addresses(): Flow<LanAddress?> = callbackFlow {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        if (manager == null) {
            trySend(null)
            awaitClose {}
            return@callbackFlow
        }
        val networks = ConcurrentHashMap<Network, LanAddress>()

        fun publish() {
            trySend(networks.values.firstOrNull())
        }

        fun read(network: Network, properties: LinkProperties?) {
            val address = properties?.let { addressOf(it) }
            if (address == null) networks.remove(network) else networks[network] = address
        }

        // The state before the first callback: the default network, when it is the Wi-Fi.
        runCatching {
            val active = manager.activeNetwork
            val wifi = active != null &&
                manager.getNetworkCapabilities(active)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            if (wifi && active != null) read(active, manager.getLinkProperties(active))
        }
        publish()

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                read(network, linkProperties)
                publish()
            }

            override fun onLost(network: Network) {
                networks.remove(network)
                publish()
            }
        }
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        val registered = runCatching { manager.registerNetworkCallback(request, callback) }.isSuccess
        awaitClose {
            if (registered) runCatching { manager.unregisterNetworkCallback(callback) }
        }
    }.distinctUntilChanged()

    private fun addressOf(properties: LinkProperties): LanAddress? =
        WifiAddresses.pick(
            properties.linkAddresses.map { link -> LinkCandidate(octets = link.address.address, prefixLength = link.prefixLength) },
        )
}
