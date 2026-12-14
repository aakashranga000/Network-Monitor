package com.networkmonitor.app

import android.Manifest
import android.app.Activity
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Icon
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import kotlin.math.roundToInt

class MainActivity : Activity() {
    private lateinit var observer: NetworkObserver
    private lateinit var networkTitle: TextView
    private lateinit var networkDetail: TextView
    private lateinit var statusLabel: TextView
    private lateinit var warning: TextView
    private lateinit var upgradePermission: LinearLayout
    private lateinit var protectionSwitch: Switch
    private lateinit var wifiSwitch: Switch

    private var monitoring = Connection.UNKNOWN
    private var awaitingConsent = false
    private var rendering = false
    private val statusListener: (ProtectionStatus) -> Unit = { render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        awaitingConsent = savedInstanceState?.getBoolean("awaiting_consent") ?: false
        observer = NetworkObserver(this) {
            monitoring = it
            if (!ProtectionState.status.mode.enabled) {
                ConnectionHistory.record(this, "phone", getString(it.title), getString(R.string.status_off))
            }
            render()
        }
        setContentView(createScreen())
        render()
    }

    override fun onStart() {
        super.onStart()
        ProtectionState.add(statusListener)
        observer.start()
    }

    override fun onResume() {
        super.onResume()
        observer.refreshPermission()
        if (ProtectionState.status.mode.enabled) sendServiceAction(ProtectionService.ACTION_REFRESH)
        render()
    }

    override fun onStop() {
        observer.stop()
        ProtectionState.remove(statusListener)
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("awaiting_consent", awaitingConsent)
        super.onSaveInstanceState(outState)
    }

    private fun createScreen(): View {
        window.setDecorFitsSystemWindows(false)
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(backgroundColor)
            setOnApplyWindowInsetsListener { view, insets ->
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
                insets
            }
        }
        val body = column().apply { setPadding(dp(24), dp(28), dp(24), dp(24)) }
        scroll.addView(body)
        body.addView(label(R.string.app_name, 25, textColor, bold = true))

        val hero = column().apply {
            background = rounded(surfaceColor, 26, borderColor)
            setPadding(dp(22), dp(20), dp(22), dp(22))
        }
        body.addView(hero, sectionParams(24))
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(label(R.string.current_connection, 14, mutedColor), LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(ImageView(this).apply { setImageResource(R.drawable.ic_network) }, LinearLayout.LayoutParams(dp(34), dp(34)))
        hero.addView(top)
        networkTitle = label(R.string.network_unknown, 40, textColor, bold = true).apply {
            id = R.id.connection_title
            letterSpacing = -0.035f
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        hero.addView(networkTitle, sectionParams(8))
        networkDetail = label(R.string.network_unknown_detail, 15, mutedColor)
        hero.addView(networkDetail, sectionParams(2))
        statusLabel = label(R.string.status_off, 14, accentColor, bold = true).apply {
            id = R.id.protection_status
            setPadding(dp(12), dp(6), dp(12), dp(6))
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        hero.addView(statusLabel, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(18) })

        body.addView(label(R.string.network_rules, 18, textColor, bold = true), sectionParams(27))
        val controls = column().apply { background = rounded(surfaceColor, 22, borderColor) }
        body.addView(controls, sectionParams(12))
        protectionSwitch = controls.addRule(R.string.five_g_only, R.string.five_g_description, R.id.five_g_switch)
        protectionSwitch.setOnCheckedChangeListener { _, checked ->
            if (!rendering) {
                if (checked) beginProtection() else sendServiceAction(ProtectionService.ACTION_STOP)
                render()
            }
        }
        controls.addView(View(this).apply { setBackgroundColor(borderColor) }, LinearLayout.LayoutParams(-1, dp(1)).apply {
            marginStart = dp(18)
            marginEnd = dp(18)
        })
        wifiSwitch = controls.addRule(R.string.allow_wifi, R.string.wifi_description, R.id.allow_wifi_switch)
        wifiSwitch.setOnCheckedChangeListener { _, checked ->
            if (!rendering) networkSettings().edit().putBoolean(ALLOW_WIFI, checked).apply()
        }

        controls.addView(column().apply {
            setPadding(dp(17), dp(8), dp(13), dp(12))
            addView(label(R.string.recovery_delay, 17, textColor, bold = true))
            addView(label(R.string.recovery_delay_detail, 14, mutedColor), sectionParams(3))
            addView(Spinner(this@MainActivity).apply {
                id = R.id.recovery_delay
                contentDescription = getString(R.string.recovery_delay)
                val options = RECOVERY_OPTIONS.map { if (it == 0) getString(R.string.recovery_immediate) else getString(R.string.recovery_seconds_value, it) }
                adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_item, options).apply {
                    setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
                }
                setSelection(RECOVERY_OPTIONS.indexOf(networkSettings().getInt(RECOVERY_SECONDS, 3)).coerceAtLeast(0))
                onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                    override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                        val seconds = RECOVERY_OPTIONS[position]
                        if (networkSettings().getInt(RECOVERY_SECONDS, 3) != seconds) {
                            networkSettings().edit().putInt(RECOVERY_SECONDS, seconds).apply()
                        }
                    }
                    override fun onNothingSelected(parent: AdapterView<*>?) = Unit
                }
            }, sectionParams(4))
        })

        warning = label(R.string.status_error_detail, 14, warningColor).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        body.addView(warning, sectionParams(15))

        upgradePermission = column().apply {
            background = rounded(surfaceColor, 18, borderColor)
            setPadding(dp(17), dp(13), dp(17), dp(14))
        }
        upgradePermission.addView(label(R.string.phone_permission_description, 14, mutedColor))
        upgradePermission.addView(Button(this).apply {
            id = R.id.phone_permission_button
            setText(R.string.phone_permission)
            isAllCaps = false
            setTextColor(backgroundColor)
            backgroundTintList = ColorStateList.valueOf(accentColor)
            setOnClickListener { requestPhonePermission() }
        }, sectionParams(8))
        body.addView(upgradePermission, sectionParams(16))
        body.addView(Button(this).apply {
            id = R.id.open_hotspot_controls
            setText(R.string.hotspot_title)
            isAllCaps = false
            setOnClickListener { startActivity(Intent(this@MainActivity, HotspotActivity::class.java)) }
        }, sectionParams(18))
        body.addView(Button(this).apply {
            id = R.id.open_history
            setText(R.string.history_title)
            isAllCaps = false
            setOnClickListener { startActivity(Intent(this@MainActivity, HistoryActivity::class.java)) }
        }, sectionParams(6))
        body.addView(Button(this).apply {
            id = R.id.add_protection_tile
            setText(R.string.tile_add)
            isAllCaps = false
            setOnClickListener { addProtectionTile() }
        }, sectionParams(6))
        return scroll
    }

    private fun LinearLayout.addRule(title: Int, description: Int, switchId: Int): Switch {
        val row = LinearLayout(this@MainActivity).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(17), dp(14), dp(13), dp(14))
        }
        val words = column()
        words.addView(label(title, 17, textColor, bold = true))
        words.addView(label(description, 14, mutedColor), sectionParams(3))
        row.addView(words, LinearLayout.LayoutParams(0, -2, 1f))
        val toggle = Switch(this@MainActivity).apply {
            id = switchId
            contentDescription = getString(title)
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            thumbTintList = checkedColors(accentColor, 0xFFBAC8C2.toInt())
            trackTintList = checkedColors(0xFF638052.toInt(), 0xFF526260.toInt())
        }
        row.addView(toggle, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(10) })
        row.setOnClickListener { if (toggle.isEnabled) toggle.toggle() }
        addView(row)
        return toggle
    }

    private fun render() {
        val status = ProtectionState.status
        val connection = if (status.mode.enabled) status.connection else monitoring
        networkTitle.setText(connection.title)
        networkDetail.setText(connection.detail)
        statusLabel.setText(status.mode.label)
        val blocked = status.mode == Protection.BLOCKED || status.mode == Protection.ERROR
        statusLabel.setTextColor(if (blocked) warningColor else accentColor)
        statusLabel.background = rounded(if (blocked) 0xFF3D2A22.toInt() else 0xFF273B2C.toInt(), 14)
        warning.visibility = if (status.mode == Protection.ERROR) View.VISIBLE else View.GONE
        upgradePermission.visibility = if (packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY) &&
            !hasPhonePermission()) View.VISIBLE else View.GONE
        rendering = true
        protectionSwitch.isEnabled = !awaitingConsent
        protectionSwitch.isChecked = status.mode.enabled || awaitingConsent
        wifiSwitch.isChecked = networkSettings().getBoolean(ALLOW_WIFI, false)
        rendering = false
    }

    private fun beginProtection() {
        val consent = VpnService.prepare(this)
        if (consent == null) enableProtection() else {
            awaitingConsent = true
            @Suppress("DEPRECATION")
            startActivityForResult(consent, VPN_CONSENT)
        }
    }

    private fun enableProtection() {
        if (!startPhoneProtection(monitoring)) return
        if (Build.VERSION.SDK_INT >= 33 && !networkSettings().getBoolean("asked_notifications", false)) {
            networkSettings().edit().putBoolean("asked_notifications", true).apply()
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), NOTIFICATION_PERMISSION)
        }
    }

    private fun addProtectionTile() {
        if (Build.VERSION.SDK_INT >= 33) {
            getSystemService(StatusBarManager::class.java).requestAddTileService(
                ComponentName(this, ProtectionTileService::class.java), getString(R.string.five_g_only),
                Icon.createWithResource(this, R.drawable.ic_tile_network), mainExecutor,
            ) { result ->
                if (result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED) {
                    Toast.makeText(this, R.string.tile_already_added, Toast.LENGTH_SHORT).show()
                }
            }
        } else {
            Toast.makeText(this, R.string.tile_manual, Toast.LENGTH_LONG).show()
        }
    }

    private fun sendServiceAction(action: String) {
        startService(Intent(this, ProtectionService::class.java).setAction(action))
    }

    @Deprecated("Activity result callback on the Android platform Activity")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != VPN_CONSENT) return
        awaitingConsent = false
        if (resultCode == RESULT_OK) enableProtection()
        else Toast.makeText(this, R.string.vpn_denied, Toast.LENGTH_SHORT).show()
        render()
    }

    private fun requestPhonePermission() {
        val preferences = networkSettings()
        if (preferences.getBoolean("asked_phone", false) &&
            !shouldShowRequestPermissionRationale(Manifest.permission.READ_PHONE_STATE)) {
            Toast.makeText(this, R.string.permission_settings, Toast.LENGTH_SHORT).show()
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            return
        }
        preferences.edit().putBoolean("asked_phone", true).apply()
        requestPermissions(arrayOf(Manifest.permission.READ_PHONE_STATE), PHONE_PERMISSION)
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code != PHONE_PERMISSION) return
        observer.refreshPermission()
        if (ProtectionState.status.mode.enabled) sendServiceAction(ProtectionService.ACTION_REFRESH)
        render()
    }

    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

    private fun label(resource: Int, size: Int, color: Int, bold: Boolean = false) = TextView(this).apply {
        setText(resource)
        textSize = size.toFloat()
        setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun sectionParams(top: Int) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) }

    private fun rounded(fill: Int, radius: Int, border: Int = Color.TRANSPARENT) = GradientDrawable().apply {
        setColor(fill)
        cornerRadius = dp(radius).toFloat()
        if (border != Color.TRANSPARENT) setStroke(dp(1), border)
    }

    private fun checkedColors(checked: Int, unchecked: Int) = ColorStateList(
        arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(checked, unchecked)
    )

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    companion object {
        private const val VPN_CONSENT = 10
        private const val PHONE_PERMISSION = 11
        private const val NOTIFICATION_PERMISSION = 12
        private val backgroundColor = 0xFF10181A.toInt()
        private val surfaceColor = 0xFF1B2829.toInt()
        private val borderColor = 0xFF334645.toInt()
        private val textColor = 0xFFF1F8F0.toInt()
        private val mutedColor = 0xFFB4C4BF.toInt()
        private val accentColor = 0xFFCBF58D.toInt()
        private val warningColor = 0xFFFFBEA1.toInt()
    }
}
