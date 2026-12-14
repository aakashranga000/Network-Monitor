package com.networkmonitor.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.telephony.SubscriptionManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyDisplayInfo
import android.telephony.TelephonyManager

internal fun Context.hasPhonePermission(): Boolean = checkSelfPermission(
    Manifest.permission.READ_PHONE_STATE
) == PackageManager.PERMISSION_GRANTED

internal class NetworkObserver(
    private val context: Context,
    private val cellularOnly: Boolean = false,
    private val onUpstreamChanged: (Network?) -> Unit = {},
    private val onConnection: (Connection) -> Unit,
) {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val telephony = context.getSystemService(TelephonyManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val physicalNetworks = mutableMapOf<Network, NetworkCapabilities>()
    private var announcedDefault: Network? = null
    private var confirmedDefault: Pair<Network, NetworkCapabilities>? = null
    private var preferredPhysicalNetwork: Network? = null
    private var observedNetwork: Network? = null
    private var capabilities: NetworkCapabilities? = null
    private var activeDataSubscription = SubscriptionManager.INVALID_SUBSCRIPTION_ID
    private var subscription = SubscriptionManager.INVALID_SUBSCRIPTION_ID
    private var display: TelephonyDisplayInfo? = null
    private var registration: Pair<TelephonyManager, TelephonyCallback>? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var physicalCallback: ConnectivityManager.NetworkCallback? = null
    private var subscriptionCallback: TelephonyCallback? = null
    private var lastConnection: Connection? = null
    private var initialConnectionPending = true

    private val offlineCheck = Runnable {
        initialConnectionPending = false
        publish()
    }

    fun start() {
        if (networkCallback != null) return
        initialConnectionPending = true
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (networkCallback !== this) return
                initialConnectionPending = false
                // A default network's capabilities arrive in the next callback. A VPN can
                // replace the default without changing the physical connection at all.
                announcedDefault = network
            }

            override fun onCapabilitiesChanged(network: Network, newCapabilities: NetworkCapabilities) {
                if (networkCallback !== this || announcedDefault != network) return
                confirmedDefault = network to newCapabilities
                if (!newCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                    preferredPhysicalNetwork = network
                }
                selectNetwork()
            }

            override fun onLost(network: Network) {
                if (networkCallback !== this) return
                if (announcedDefault == network) announcedDefault = null
                if (confirmedDefault?.first != network) return
                confirmedDefault = null
                selectNetwork()
            }
        }
        connectivity.registerDefaultNetworkCallback(callback, mainHandler)
        networkCallback = callback

        val physical = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, newCapabilities: NetworkCapabilities) {
                if (physicalCallback !== this) return
                physicalNetworks[network] = newCapabilities
                selectNetwork()
            }

            override fun onLost(network: Network) {
                if (physicalCallback !== this) return
                physicalNetworks.remove(network)
                if (confirmedDefault?.first == network) confirmedDefault = null
                selectNetwork()
            }
        }
        val builder = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        if (cellularOnly) {
            builder.addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            connectivity.requestNetwork(builder.build(), physical, mainHandler)
        } else {
            connectivity.registerNetworkCallback(builder.build(), physical, mainHandler)
        }
        physicalCallback = physical
        refreshPermission()
        mainHandler.postDelayed(offlineCheck, 600)
        publish()
    }

    private fun selectNetwork() {
        val direct = confirmedDefault?.takeUnless {
            it.second.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
                (cellularOnly && !it.second.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR))
        }
        val physical = if (direct == null) bestPhysicalNetwork() else null
        val selected = direct?.first ?: physical?.key
        if (observedNetwork != selected) onUpstreamChanged(selected)
        observedNetwork = selected
        capabilities = direct?.second ?: physical?.value
        refreshDisplayCallback()
        publish()
    }

    private fun bestPhysicalNetwork(): Map.Entry<Network, NetworkCapabilities>? =
        physicalNetworks.entries.maxWithOrNull(
            compareBy<Map.Entry<Network, NetworkCapabilities>> {
                it.value.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            }.thenBy { it.key == preferredPhysicalNetwork }.thenBy {
                when {
                    it.value.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> 2
                    it.value.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> 1
                    else -> 0
                }
            }
        )

    fun refreshPermission() {
        if (networkCallback == null) return
        val manager = telephony
        if (manager != null && context.hasPhonePermission()) {
            activeDataSubscription = SubscriptionManager.getActiveDataSubscriptionId()
            if (subscriptionCallback == null) {
                val callback = object : TelephonyCallback(), TelephonyCallback.ActiveDataSubscriptionIdListener {
                    override fun onActiveDataSubscriptionIdChanged(subId: Int) {
                        if (subscriptionCallback !== this) return
                        activeDataSubscription = subId
                        refreshDisplayCallback()
                        publish()
                    }
                }
                try {
                    manager.registerTelephonyCallback(context.mainExecutor, callback)
                    subscriptionCallback = callback
                } catch (_: SecurityException) {
                    // A policy or permission change can prevent mobile network detection.
                }
            }
        } else {
            subscriptionCallback?.let { manager?.unregisterTelephonyCallback(it) }
            subscriptionCallback = null
            activeDataSubscription = SubscriptionManager.INVALID_SUBSCRIPTION_ID
        }
        refreshDisplayCallback()
        publish()
    }

    private fun refreshDisplayCallback() {
        val manager = telephony
        if (manager == null || !context.hasPhonePermission()) {
            clearDisplayCallback()
            return
        }

        // Keep the active SIM listener across VPN changes. Its reading only affects the
        // policy when the selected physical connection is cellular.
        val network = capabilities
        val requestedSubscription = if (Build.VERSION.SDK_INT >= 35 &&
            network?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
        ) {
            network.subscriptionIds.singleOrNull() ?: activeDataSubscription
        } else {
            activeDataSubscription
        }
        if (subscription == requestedSubscription && registration != null) return
        clearDisplayCallback()
        if (!SubscriptionManager.isValidSubscriptionId(requestedSubscription)) return
        val scopedManager = manager.createForSubscriptionId(requestedSubscription)
        val callback = object : TelephonyCallback(), TelephonyCallback.DisplayInfoListener {
            override fun onDisplayInfoChanged(info: TelephonyDisplayInfo) {
                if (registration?.second !== this) return
                display = info
                publish()
            }
        }
        try {
            scopedManager.registerTelephonyCallback(context.mainExecutor, callback)
            subscription = requestedSubscription
            registration = scopedManager to callback
        } catch (_: SecurityException) {
            // Stay on an unknown cellular type when Android restricts access.
        }
    }

    private fun clearDisplayCallback() {
        registration?.let { (manager, callback) -> manager.unregisterTelephonyCallback(callback) }
        registration = null
        subscription = SubscriptionManager.INVALID_SUBSCRIPTION_ID
        display = null
    }

    private fun publish() {
        val network = capabilities
        val info = display
        val connection = when {
            observedNetwork == null && !initialConnectionPending -> Connection.OFFLINE
            network == null -> Connection.UNKNOWN
            network.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> Connection.OTHER
            network.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> Connection.WIFI
            network.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ->
                info?.let { Connection.mobile(it.networkType, it.overrideNetworkType) }
                    ?: Connection.UNKNOWN_MOBILE
            else -> Connection.OTHER
        }
        emit(connection)
    }

    private fun emit(connection: Connection) {
        if (lastConnection != connection) {
            lastConnection = connection
            onConnection(connection)
        }
    }

    fun stop() {
        mainHandler.removeCallbacks(offlineCheck)
        networkCallback?.let(connectivity::unregisterNetworkCallback)
        networkCallback = null
        physicalCallback?.let(connectivity::unregisterNetworkCallback)
        physicalCallback = null
        physicalNetworks.clear()
        announcedDefault = null
        confirmedDefault = null
        preferredPhysicalNetwork = null
        subscriptionCallback?.let { telephony?.unregisterTelephonyCallback(it) }
        subscriptionCallback = null
        activeDataSubscription = SubscriptionManager.INVALID_SUBSCRIPTION_ID
        clearDisplayCallback()
        observedNetwork = null
        capabilities = null
        lastConnection = null
    }
}
