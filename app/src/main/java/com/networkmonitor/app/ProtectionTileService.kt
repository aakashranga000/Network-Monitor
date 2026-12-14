package com.networkmonitor.app

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

class ProtectionTileService : TileService() {
    private val listener: (ProtectionStatus) -> Unit = ::updateTile

    override fun onStartListening() {
        super.onStartListening()
        ProtectionState.add(listener)
    }

    override fun onStopListening() {
        ProtectionState.remove(listener)
        super.onStopListening()
    }

    override fun onDestroy() {
        ProtectionState.remove(listener)
        super.onDestroy()
    }

    override fun onClick() {
        super.onClick()
        if (isLocked) unlockAndRun(::toggle) else toggle()
    }

    private fun toggle() {
        if (ProtectionState.status.mode.enabled) {
            startService(Intent(this, ProtectionService::class.java).setAction(ProtectionService.ACTION_STOP))
        } else if (!hasPhonePermission() || VpnService.prepare(this) != null || !startPhoneProtection()) {
            val request = Intent(this, TileConsentActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (Build.VERSION.SDK_INT >= 34) {
                startActivityAndCollapse(PendingIntent.getActivity(this, 0, request, PendingIntent.FLAG_IMMUTABLE))
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(request)
            }
        }
    }

    private fun updateTile(status: ProtectionStatus) {
        qsTile?.apply {
            state = if (status.mode.enabled) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            subtitle = getString(status.mode.label)
            updateTile()
        }
    }
}

class TileConsentActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return
        if (hasPhonePermission()) requestVpn() else requestPermissions(arrayOf(Manifest.permission.READ_PHONE_STATE), PHONE)
    }

    private fun requestVpn() {
        val request = VpnService.prepare(this)
        if (request == null) enable() else {
            @Suppress("DEPRECATION")
            startActivityForResult(request, VPN)
        }
    }

    private fun enable() {
        if (!startPhoneProtection()) startActivity(Intent(this, MainActivity::class.java))
        finish()
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code == PHONE) {
            if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED) requestVpn() else finish()
        }
    }

    @Deprecated("Activity result callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == VPN) {
            if (resultCode == RESULT_OK) enable() else finish()
        }
    }

    companion object {
        private const val PHONE = 1
        private const val VPN = 2
    }
}
