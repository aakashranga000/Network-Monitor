package com.networkmonitor.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Network
import android.os.Handler
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.text.NumberFormat
import java.time.Duration
import java.time.ZonedDateTime
import java.util.concurrent.atomic.AtomicBoolean

internal fun mbps(kbps: Int): String = NumberFormat.getNumberInstance().apply {
    maximumFractionDigits = 3
}.format(kbps / 1000.0)

internal data class SharingStatus(
    val enabled: Boolean = false,
    val label: Int = R.string.hotspot_idle,
    val access: HotspotAccess? = null,
    val connection: Connection = Connection.UNKNOWN,
    val rateKbps: Int = 0,
    val uploadKbps: Int = 0,
    val usage: UsageToday? = null,
    val budgetMb: Int = 0,
) {
    fun text(context: Context): String = when (label) {
        R.string.hotspot_limited, R.string.hotspot_budget_limited, R.string.hotspot_recover_limited ->
            context.getString(label, mbps(rateKbps))
        else -> context.getString(label)
    }
}

internal object SharingState {
    private val observers = mutableSetOf<(SharingStatus) -> Unit>()
    var value = SharingStatus()
        private set

    fun update(status: SharingStatus) {
        if (status == value) return
        value = status
        observers.toList().forEach { it(status) }
    }

    fun add(observer: (SharingStatus) -> Unit) {
        observers.add(observer)
        observer(value)
    }

    fun remove(observer: (SharingStatus) -> Unit) {
        observers.remove(observer)
    }
}

class HotspotService : Service() {
    private lateinit var hotspot: ManagedHotspot
    private lateinit var observer: NetworkObserver
    private lateinit var notifications: NotificationManager
    private lateinit var usage: HotspotUsage
    private lateinit var settings: SharedPreferences
    private val handler = Handler(Looper.getMainLooper())
    private val recovery = FiveGRecovery(SystemClock::uptimeMillis)
    private val reevaluate = Runnable { applyRules() }
    private val midnight = Runnable {
        applyRules()
        scheduleMidnight()
    }
    private val usageQueued = AtomicBoolean()
    private val refreshUsage = Runnable { publishUsage() }
    private val settingsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == RECOVERY_SECONDS) applyRules()
    }
    @Volatile private var upstream: Network? = null
    @Volatile private var countBelow5g = true
    private var connection = Connection.UNKNOWN
    private var fallback = Connection.UNKNOWN
    private var access: HotspotAccess? = null
    private var mode = HotspotMode.LIMIT_SPEED
    @Volatile private var limits = HotspotLimits()
    private var decision = HotspotDecision(false)
    private var settling = false
    private var running = false

    override fun onCreate() {
        super.onCreate()
        settings = networkSettings()
        usage = HotspotUsage(this)
        notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.hotspot_title), NotificationManager.IMPORTANCE_LOW)
        )
        observer = NetworkObserver(this, cellularOnly = true, onUpstreamChanged = { upstream = it }) {
            connection = it
            applyRules()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopWithStatus(R.string.hotspot_idle)
            return START_NOT_STICKY
        }
        if (running || intent?.action != ACTION_START) return START_NOT_STICKY
        val index = settings.getInt("sharing_mode", HotspotMode.LIMIT_SPEED.ordinal)
        mode = HotspotMode.entries.getOrElse(index) { HotspotMode.LIMIT_SPEED }
        limits = settings.hotspotLimits()
        connection = Connection.UNKNOWN
        fallback = Connection.UNKNOWN
        access = null
        try {
            startForeground(NOTIFICATION_ID, notification(getString(R.string.hotspot_starting)))
            val credentials = settings.hotspotCredentials()
            if (!credentials.validName() || !credentials.validPassword()) {
                stopWithStatus(R.string.hotspot_credentials_required)
                return START_NOT_STICKY
            }
            hotspot = ManagedHotspot(this, credentials, ::connect, { assigned ->
                access = assigned
                if (running) publish()
            }, ::stopWithStatus, ::recordTransfer)
            running = true
            settings.registerOnSharedPreferenceChangeListener(settingsListener)
            observer.start()
            applyRules()
            if (running) scheduleMidnight()
        } catch (_: RuntimeException) {
            stopWithStatus(R.string.hotspot_unavailable)
        }
        return START_NOT_STICKY
    }

    private fun applyRules() {
        if (!running) return
        val on5g = connection.allowsInternet(allowWifi = false)
        countBelow5g = !on5g
        if (!on5g) fallback = connection
        val remaining = recovery.remainingMillis(on5g, settings.getInt(RECOVERY_SECONDS, 3).coerceIn(0, 10))
        settling = remaining > 0L
        handler.removeCallbacks(reevaluate)
        if (settling) handler.postDelayed(reevaluate, remaining)
        decision = mode.decide(fallback, on5g && !settling, limits, usage.snapshot().below5g)
        hotspot.apply(decision)
        if (running) publish()
    }

    private fun publish() {
        val label = when {
            !decision.enabled && decision.budgetReached -> R.string.hotspot_budget_paused
            !decision.enabled && settling -> R.string.hotspot_recovering
            !decision.enabled -> R.string.hotspot_paused
            access == null -> R.string.hotspot_starting
            upstream == null -> R.string.hotspot_waiting_mobile
            decision.budgetReached -> R.string.hotspot_budget_limited
            settling -> R.string.hotspot_recover_limited
            decision.downloadKbps > 0 -> R.string.hotspot_limited
            else -> R.string.hotspot_full_speed
        }
        val previous = SharingState.value
        val status = SharingStatus(
            true, label, access, connection, decision.downloadKbps, decision.uploadKbps,
            usage.snapshot(), if (mode == HotspotMode.LIMIT_SPEED) limits.budgetMb else 0,
        )
        SharingState.update(status)
        if (status.label != previous.label || status.rateKbps != previous.rateKbps || status.connection != previous.connection) {
            notifications.notify(NOTIFICATION_ID, notification(status.text(this)))
            ConnectionHistory.record(this, "hotspot", getString(connection.title), status.text(this))
        }
    }

    private fun recordTransfer(bytes: Int) {
        val reached = usage.record(bytes, countBelow5g, limits.budgetBytes)
        if (reached) {
            handler.removeCallbacks(refreshUsage)
            handler.post(refreshUsage)
        } else if (usageQueued.compareAndSet(false, true)) {
            handler.postDelayed(refreshUsage, 1000)
        }
    }

    private fun publishUsage() {
        usageQueued.set(false)
        usage.checkpoint()
        applyRules()
    }

    private fun scheduleMidnight() {
        handler.removeCallbacks(midnight)
        val now = ZonedDateTime.now()
        val next = now.toLocalDate().plusDays(1).atStartOfDay(now.zone)
        handler.postDelayed(midnight, Duration.between(now, next).toMillis().coerceAtLeast(1))
    }

    private fun connect(host: String): Socket {
        val network = upstream ?: throw IOException("Mobile data is unavailable")
        val addresses = network.getAllByName(host).filter(::isPublicAddress)
        var lastError: IOException? = null
        for (address in addresses.take(4)) {
            val socket = Socket()
            try {
                if (!ProtectionService.protectHotspotSocket(socket)) throw IOException("Could not bind hotspot socket")
                network.bindSocket(socket)
                socket.connect(InetSocketAddress(address, 443), 5_000)
                return socket
            } catch (error: IOException) {
                lastError = error
                runCatching { socket.close() }
            } catch (error: SecurityException) {
                runCatching { socket.close() }
                throw IOException("Mobile data access was denied", error)
            }
        }
        throw lastError ?: IOException("Hotspot proxy requires a public HTTPS destination")
    }

    private fun isPublicAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
            address.isSiteLocalAddress || address.isMulticastAddress
        ) return false
        val bytes = address.address.map { it.toInt() and 0xff }
        return if (bytes.size == 16) {
            // Global unicast IPv6, or a public IPv4 address behind the standard NAT64 prefix.
            bytes[0] in 0x20..0x3f || (
                bytes.take(12) == listOf(0, 0x64, 0xff, 0x9b, 0, 0, 0, 0, 0, 0, 0, 0) &&
                    isPublicAddress(InetAddress.getByAddress(address.address.copyOfRange(12, 16)))
                )
        } else {
            bytes[0] in 1..223 && (bytes[0] != 100 || bytes[1] !in 64..127) &&
                (bytes[0] != 198 || bytes[1] !in 18..19)
        }
    }

    private fun notification(status: String): Notification {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(this, 2, Intent(this, HotspotActivity::class.java), flags)
        val stop = PendingIntent.getService(this, 3, Intent(this, HotspotService::class.java).setAction(ACTION_STOP), flags)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_network)
            .setContentTitle(getString(R.string.hotspot_title))
            .setContentText(status)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.hotspot_stop), stop).build())
            .build()
    }

    private fun stopWithStatus(label: Int) {
        release()
        SharingState.update(SharingStatus(label = label, usage = usage.snapshot()))
        ConnectionHistory.record(this, "hotspot", getString(connection.title), getString(label))
        stopSelf()
    }

    private fun release() {
        running = false
        recovery.remainingMillis(false, 0)
        settings.unregisterOnSharedPreferenceChangeListener(settingsListener)
        handler.removeCallbacksAndMessages(null)
        observer.stop()
        upstream = null
        if (::hotspot.isInitialized) hotspot.close()
        usageQueued.set(false)
        usage.checkpoint()
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    override fun onDestroy() {
        release()
        if (SharingState.value.enabled) SharingState.update(SharingStatus())
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        internal const val ACTION_START = "com.networkmonitor.app.HOTSPOT_START"
        internal const val ACTION_STOP = "com.networkmonitor.app.HOTSPOT_STOP"
        private const val CHANNEL = "managed_hotspot"
        private const val NOTIFICATION_ID = 6
    }
}
