package com.networkmonitor.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.VpnService
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import java.net.Socket

internal enum class Protection(val label: Int) {
    OFF(R.string.status_off), STARTING(R.string.status_starting),
    RECOVERING(R.string.status_recovering),
    ALLOWED(R.string.status_allowed), BLOCKED(R.string.status_blocked), ERROR(R.string.status_error);

    val enabled get() = this != OFF && this != ERROR
}

internal data class ProtectionStatus(val mode: Protection, val connection: Connection = Connection.UNKNOWN)

internal object ProtectionState {
    private val listeners = mutableSetOf<(ProtectionStatus) -> Unit>()
    var status = ProtectionStatus(Protection.OFF)
        private set

    fun update(newStatus: ProtectionStatus) {
        if (status == newStatus) return
        status = newStatus
        listeners.toList().forEach { it(newStatus) }
    }

    fun add(listener: (ProtectionStatus) -> Unit) {
        listeners.add(listener)
        listener(status)
    }

    fun remove(listener: (ProtectionStatus) -> Unit) {
        listeners.remove(listener)
    }
}

internal const val ALLOW_WIFI = "allow_wifi"
internal fun Context.networkSettings(): SharedPreferences = getSharedPreferences("network_rules", Context.MODE_PRIVATE)

internal fun Context.startPhoneProtection(connection: Connection = Connection.UNKNOWN): Boolean {
    if (ProtectionState.status.mode.enabled) return true
    return try {
        ProtectionState.update(ProtectionStatus(Protection.STARTING, connection))
        startForegroundService(Intent(this, ProtectionService::class.java).setAction(ProtectionService.ACTION_START))
        true
    } catch (_: RuntimeException) {
        ProtectionState.update(ProtectionStatus(Protection.ERROR, connection))
        false
    }
}

class ProtectionService : VpnService() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var observer: NetworkObserver
    private lateinit var notifications: NotificationManager
    private lateinit var settings: SharedPreferences
    private var tunnel: ParcelFileDescriptor? = null
    private var connection = Connection.UNKNOWN
    private var running = false
    private val recovery = FiveGRecovery(SystemClock::uptimeMillis)
    private val reevaluate = Runnable { applyRules() }
    private val settingsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == ALLOW_WIFI || key == RECOVERY_SECONDS) applyRules()
    }

    override fun onCreate() {
        super.onCreate()
        activeService = this
        settings = networkSettings()
        observer = NetworkObserver(this) {
            connection = it
            applyRules()
        }
        notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.notification_channel), NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopProtection(Protection.OFF)
                return START_NOT_STICKY
            }
            ACTION_REFRESH -> {
                if (running) observer.refreshPermission() else stopSelf(startId)
                return if (running) START_STICKY else START_NOT_STICKY
            }
        }
        if (running) return START_STICKY

        return try {
            val initialStatus = ProtectionStatus(Protection.STARTING)
            startForeground(NOTIFICATION_ID, notification(initialStatus))
            ProtectionState.update(initialStatus)
            running = true
            settings.registerOnSharedPreferenceChangeListener(settingsListener)
            // Begin with a closed route until the physical connection is known.
            applyRules()
            if (running) observer.start()
            if (running) START_STICKY else START_NOT_STICKY
        } catch (error: RuntimeException) {
            Log.e(TAG, "Could not start network protection", error)
            stopProtection(Protection.ERROR)
            START_NOT_STICKY
        }
    }

    private fun applyRules() {
        if (!running) return
        val allowWifi = settings.getBoolean(ALLOW_WIFI, false)
        val on5g = connection.allowsInternet(allowWifi = false)
        val remaining = recovery.remainingMillis(on5g, settings.getInt(RECOVERY_SECONDS, 3).coerceIn(0, 10))
        mainHandler.removeCallbacks(reevaluate)
        if (remaining > 0) mainHandler.postDelayed(reevaluate, remaining)
        val mode = if (connection.allowsInternet(allowWifi) && remaining == 0L) {
            closeTunnel()
            Protection.ALLOWED
        } else {
            if (tunnel == null) {
                try {
                    tunnel = Builder()
                        .setSession(getString(R.string.app_name))
                        .setUnderlyingNetworks(emptyArray())
                        .setMetered(false)
                        .addAddress("192.0.2.1", 32)
                        .addAddress("2001:db8::1", 128)
                        .addRoute("0.0.0.0", 0)
                        .addRoute("::", 0)
                        .addDnsServer("192.0.2.2")
                        .addDnsServer("2001:db8::2")
                        .establish()
                } catch (error: RuntimeException) {
                    Log.e(TAG, "Could not establish the blocking VPN", error)
                }
                if (tunnel == null) {
                    stopProtection(Protection.ERROR)
                    return
                }
            }
            when {
                remaining > 0 -> Protection.RECOVERING
                connection == Connection.UNKNOWN -> Protection.STARTING
                else -> Protection.BLOCKED
            }
        }
        val status = ProtectionStatus(mode, connection)
        if (ProtectionState.status != status) {
            ProtectionState.update(status)
            notifications.notify(NOTIFICATION_ID, notification(status))
            ConnectionHistory.record(this, "phone", getString(connection.title), getString(mode.label))
        }
    }

    private fun notification(status: ProtectionStatus): Notification {
        val pendingFlags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), pendingFlags)
        val stop = PendingIntent.getService(this, 1, Intent(this, javaClass).setAction(ACTION_STOP), pendingFlags)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_network)
            .setContentTitle(getString(R.string.five_g_only))
            .setContentText(getString(R.string.notification_message, getString(status.mode.label), getString(status.connection.title)))
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, getString(R.string.stop_protection), stop).build())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun closeTunnel() {
        tunnel?.let { descriptor ->
            runCatching { descriptor.close() }.onFailure { Log.w(TAG, "Could not close VPN descriptor", it) }
        }
        tunnel = null
    }

    private fun stopProtection(mode: Protection) {
        release()
        ProtectionState.update(ProtectionStatus(mode, connection))
        ConnectionHistory.record(this, "phone", getString(connection.title), getString(mode.label))
        stopSelf()
    }

    private fun release() {
        running = false
        recovery.remainingMillis(false, 0)
        mainHandler.removeCallbacks(reevaluate)
        settings.unregisterOnSharedPreferenceChangeListener(settingsListener)
        observer.stop()
        closeTunnel()
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    override fun onRevoke() {
        mainHandler.post { if (running) stopProtection(Protection.ERROR) }
    }

    override fun onDestroy() {
        if (activeService === this) activeService = null
        mainHandler.removeCallbacksAndMessages(null)
        release()
        if (ProtectionState.status.mode.enabled) ProtectionState.update(ProtectionStatus(Protection.OFF))
        super.onDestroy()
    }

    companion object {
        @Volatile private var activeService: ProtectionService? = null

        internal fun protectHotspotSocket(socket: Socket): Boolean = activeService?.protect(socket) ?: true

        internal const val ACTION_START = "com.networkmonitor.app.START"
        internal const val ACTION_STOP = "com.networkmonitor.app.STOP"
        internal const val ACTION_REFRESH = "com.networkmonitor.app.REFRESH"
        private const val TAG = "NetworkProtection"
        private const val CHANNEL = "network_protection"
        private const val NOTIFICATION_ID = 5
    }
}
