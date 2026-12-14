package com.networkmonitor.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Handler
import android.os.Looper

internal class DirectHotspot(
    context: Context,
    private val credentials: HotspotCredentials,
    private val onReady: (String) -> Unit,
    private val onError: (Int) -> Unit,
    private val onClosed: () -> Unit,
) : AutoCloseable {
    // Removing a Wi-Fi Direct group can outlive the service that started it.
    private val appContext = context.applicationContext
    private val manager = appContext.getSystemService(WifiP2pManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var channel: WifiP2pManager.Channel? = null
    private var creating = false
    private var ownsGroup = false
    private var listening = false
    private var closing = false
    private var finished = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!ownsGroup || closing) return
            val current = channel ?: return
            manager?.requestGroupInfo(current) { group ->
                if (ownsGroup && !closing && !hasRequestedName(group)) {
                    ownsGroup = false
                    fail(R.string.hotspot_stopped)
                }
            }
        }
    }

    fun start() {
        val service = manager
        if (service == null || !appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_DIRECT)) {
            fail(R.string.hotspot_direct_unavailable)
            return
        }
        if (appContext.getSystemService(WifiManager::class.java)?.isWifiEnabled != true) {
            fail(R.string.hotspot_direct_enable_wifi)
            return
        }
        try {
            val current = service.initialize(appContext, Looper.getMainLooper()) {
                channel = null
                if (closing) finish() else fail(R.string.hotspot_stopped)
            }
            if (current == null) {
                fail(R.string.hotspot_direct_unavailable)
                return
            }
            channel = current
            service.requestGroupInfo(current) { existing ->
                if (closing) finish()
                else if (existing != null) fail(R.string.hotspot_direct_busy)
                else createGroup(service, current)
            }
        } catch (_: SecurityException) {
            fail(R.string.hotspot_permission_needed)
        }
    }

    private fun createGroup(service: WifiP2pManager, current: WifiP2pManager.Channel) {
        creating = true
        try {
            val config = WifiP2pConfig.Builder()
                .setNetworkName(credentials.networkName)
                .setPassphrase(credentials.password)
                .enablePersistentMode(false)
                .build()
            service.createGroup(current, config, object : WifiP2pManager.ActionListener {
                override fun onSuccess() { awaitGroup(40) }

                override fun onFailure(reason: Int) {
                    creating = false
                    if (closing) finish() else fail(R.string.hotspot_direct_unavailable)
                }
            })
        } catch (_: SecurityException) {
            creating = false
            fail(R.string.hotspot_permission_needed)
        } catch (_: IllegalArgumentException) {
            creating = false
            fail(R.string.hotspot_credentials_rejected)
        }
    }

    private fun awaitGroup(retries: Int) {
        val current = channel ?: return
        manager?.requestGroupInfo(current) { group ->
            val interfaceName = group?.`interface`
            when {
                hasRequestedName(group) && (closing || group?.passphrase == credentials.password &&
                    !interfaceName.isNullOrEmpty()) -> {
                    creating = false
                    ownsGroup = true
                    if (closing) removeOwnedGroup() else {
                        val filter = IntentFilter(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
                        if (Build.VERSION.SDK_INT >= 33) {
                            appContext.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
                        } else {
                            @Suppress("UnspecifiedRegisterReceiverFlag")
                            appContext.registerReceiver(receiver, filter)
                        }
                        listening = true
                        onReady(requireNotNull(interfaceName))
                    }
                }
                retries > 0 && (group == null || hasRequestedName(group)) -> {
                    ownsGroup = hasRequestedName(group)
                    handler.postDelayed({ awaitGroup(retries - 1) }, 250)
                }
                else -> {
                    creating = false
                    if (closing) finish() else fail(R.string.hotspot_direct_unavailable)
                }
            }
        }
    }

    private fun hasRequestedName(group: WifiP2pGroup?): Boolean = group?.isGroupOwner == true &&
        group.networkName == credentials.networkName

    private fun removeOwnedGroup() {
        val current = channel
        if (current == null || manager == null) {
            finish()
            return
        }
        manager.requestGroupInfo(current) { group ->
            if (!hasRequestedName(group)) finish()
            else manager.removeGroup(current, object : WifiP2pManager.ActionListener {
                override fun onSuccess() { awaitRemoval(20) }
                override fun onFailure(reason: Int) { awaitRemoval(4) }
            })
        }
    }

    private fun awaitRemoval(retries: Int) {
        val current = channel ?: return
        manager?.requestGroupInfo(current) { group ->
            when {
                !hasRequestedName(group) -> finish()
                retries > 0 -> handler.postDelayed({ awaitRemoval(retries - 1) }, 250)
                else -> fail(R.string.hotspot_direct_stop_failed)
            }
        }
    }

    private fun fail(message: Int) {
        if (finished) return
        val alreadyClosing = closing
        onError(message)
        if (alreadyClosing) finish() else close()
    }

    private fun finish() {
        if (finished) return
        finished = true
        handler.removeCallbacksAndMessages(null)
        channel?.close()
        channel = null
        onClosed()
    }

    override fun close() {
        if (closing || finished) return
        closing = true
        if (listening) {
            listening = false
            appContext.unregisterReceiver(receiver)
        }
        when {
            ownsGroup -> removeOwnedGroup()
            !creating -> finish()
        }
    }
}
