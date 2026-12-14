package com.networkmonitor.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.Socket

internal data class HotspotAccess(val ssid: String, val password: String, val host: String, val port: Int)

internal class ManagedHotspot(
    private val context: Context,
    private val credentials: HotspotCredentials,
    private val connect: (String) -> Socket,
    private val onAccess: (HotspotAccess?) -> Unit,
    private val onError: (Int) -> Unit,
    private val onTransfer: (Int) -> Unit = {},
) : AutoCloseable {
    private val handler = Handler(Looper.getMainLooper())
    private val limiter = DownloadLimiter()
    private val uploadLimiter = DownloadLimiter()
    private var direct: DirectHotspot? = null
    private var proxy: HotspotProxy? = null
    private var wanted = false
    private var closed = false
    private var nextStart = 0L
    private val startPending = Runnable {
        if (wanted && !closed && direct == null) start()
    }

    fun apply(decision: HotspotDecision) {
        if (closed) return
        limiter.setRate(decision.downloadKbps * 125)
        uploadLimiter.setRate(decision.uploadKbps * 125)
        wanted = decision.enabled
        if (!wanted) {
            stopAccess()
        } else if (direct == null) {
            scheduleStart()
        }
    }

    private fun scheduleStart() {
        handler.removeCallbacks(startPending)
        val delay = nextStart - SystemClock.uptimeMillis()
        if (delay > 0) handler.postDelayed(startPending, delay) else startPending.run()
    }

    private fun start() {
        val session = DirectHotspot(context, credentials, { interfaceName ->
            findGateway(interfaceName, 24)
        }, { error ->
            if (!closed) {
                wanted = false
                onError(error)
            }
        }, {
            direct = null
            nextStart = SystemClock.uptimeMillis() + 750
            if (wanted && !closed) scheduleStart()
        })
        direct = session
        session.start()
    }

    private fun findGateway(interfaceName: String, retries: Int) {
        if (!wanted || closed) return
        val gateway = wifiDirectAddress(interfaceName)
        if (gateway == null) {
            if (retries > 0) {
                handler.postDelayed({ findGateway(interfaceName, retries - 1) }, 250)
            } else {
                stopAccess()
                onError(R.string.hotspot_gateway_unavailable)
            }
            return
        }
        val listener = try {
            HotspotProxy(gateway, 8899, limiter, uploadLimiter, onTransfer, connect)
        } catch (_: IOException) {
            stopAccess()
            onError(R.string.hotspot_gateway_unavailable)
            return
        }
        proxy = listener
        onAccess(HotspotAccess(credentials.networkName, credentials.password, gateway.hostAddress.orEmpty(), listener.port))
    }

    private fun stopAccess() {
        handler.removeCallbacksAndMessages(null)
        val active = proxy
        proxy = null
        active?.close()
        direct?.close()
        if (active != null) onAccess(null)
    }

    override fun close() {
        closed = true
        wanted = false
        stopAccess()
    }

    private fun wifiDirectAddress(interfaceName: String): Inet4Address? = try {
        NetworkInterface.getByName(interfaceName)?.inetAddresses?.toList().orEmpty()
            .filterIsInstance<Inet4Address>().singleOrNull { it.isSiteLocalAddress }
    } catch (_: IOException) {
        null
    }
}
