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
import java.util.concurrent.atomic.AtomicReference

/**
 * What the phone's Wi-Fi is now (FR-SND-016).
 *
 * [address] is the usable private address the server listens on, or null. [onWifi] is true while any Wi-Fi network is up, so a null
 * address with [onWifi] set means the Wi-Fi has no address a computer on the same network can reach (an IPv6-only or public address),
 * which the screen says differently from having no Wi-Fi at all.
 */
internal data class WifiReading(val address: LanAddress?, val onWifi: Boolean)

/**
 * The phone's Wi-Fi as it changes (FR-SND-016): the usable address while a Wi-Fi network with one is up, and whether any Wi-Fi network is up.
 *
 * It watches Wi-Fi networks rather than the default network, because a Wi-Fi with no internet (a router that is only a LAN, a
 * printer's own hotspot) is often not the default and is still exactly where a computer can reach the phone. The address is read
 * from the network's `LinkProperties` and chosen by [WifiAddresses]. A phone's own hotspot is not a Wi-Fi network here, so it reads as
 * no Wi-Fi.
 */
internal class WifiWatcher(private val context: Context) {
    fun addresses(): Flow<WifiReading> = callbackFlow {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        if (manager == null) {
            trySend(WifiReading(address = null, onWifi = false))
            awaitClose {}
            return@callbackFlow
        }
        val networks = ConcurrentHashMap<Network, LanAddress>()
        // Every Wi-Fi network that is up, with or without a usable address. The request below only asks for Wi-Fi networks.
        val wifiUp = ConcurrentHashMap.newKeySet<Network>()

        // The network whose address is reported: the active network's when it has one, otherwise the one reported before while it keeps an
        // address. A second Wi-Fi network joining then does not change the address a session is served on.
        val reported = AtomicReference<Network?>()

        fun publish() {
            val active = runCatching { manager.activeNetwork }.getOrNull()
            val kept = reported.get()?.takeIf { networks.containsKey(it) }
            val chosen = when {
                active != null && networks.containsKey(active) -> active
                kept != null -> kept
                else -> networks.keys.firstOrNull()
            }
            reported.set(chosen)
            trySend(WifiReading(address = chosen?.let { networks[it] }, onWifi = wifiUp.isNotEmpty()))
        }

        fun read(network: Network, properties: LinkProperties?) {
            wifiUp.add(network)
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
            override fun onAvailable(network: Network) {
                wifiUp.add(network)
                publish()
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                read(network, linkProperties)
                publish()
            }

            override fun onLost(network: Network) {
                networks.remove(network)
                wifiUp.remove(network)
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
