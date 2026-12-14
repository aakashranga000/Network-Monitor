package com.networkmonitor.app

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.text.format.Formatter
import android.view.View
import android.view.WindowInsets
import android.widget.ArrayAdapter
import android.widget.AdapterView
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ImageView
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import java.time.LocalDate
import kotlin.math.roundToInt

class HotspotActivity : Activity() {
    private lateinit var modes: RadioGroup
    private lateinit var hotspotName: EditText
    private lateinit var hotspotPassword: EditText
    private lateinit var rate: Spinner
    private lateinit var lowerRate: Spinner
    private lateinit var uploadRate: Spinner
    private lateinit var budget: Spinner
    private lateinit var budgetAction: Spinner
    private lateinit var budgetActionRow: LinearLayout
    private lateinit var rateRow: LinearLayout
    private lateinit var status: TextView
    private lateinit var credentials: TextView
    private lateinit var instructions: TextView
    private lateinit var usageLabel: TextView
    private lateinit var joinQr: ImageView
    private lateinit var copyProxy: Button
    private lateinit var start: Button
    private var shownAccess: HotspotAccess? = null
    private val refresh: (SharingStatus) -> Unit = ::render

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION")
        window.setDecorFitsSystemWindows(false)
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            setOnApplyWindowInsetsListener { view, insets ->
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
                insets
            }
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(20), dp(24), dp(24))
        }
        scroll.addView(body)
        body.addView(Button(this).apply {
            setText(R.string.hotspot_back)
            isAllCaps = false
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(-2, -2))
        body.addView(label(R.string.hotspot_title, 29, bold = true), row(16))
        body.addView(label(R.string.hotspot_intro, 15), row(8))

        modes = RadioGroup(this).apply {
            orientation = RadioGroup.VERTICAL
            addView(option(R.id.hotspot_mode_off, R.string.hotspot_mode_off))
            addView(option(R.id.hotspot_mode_limit, R.string.hotspot_mode_limit))
        }
        body.addView(modes, row(20))
        modes.check(
            if (networkSettings().getInt("sharing_mode", HotspotMode.LIMIT_SPEED.ordinal) == HotspotMode.TURN_OFF.ordinal) {
                R.id.hotspot_mode_off
            } else {
                R.id.hotspot_mode_limit
            }
        )
        val savedCredentials = networkSettings().hotspotCredentials()
        body.addView(label(R.string.hotspot_name, 16, bold = true), row(12))
        body.addView(label(R.string.hotspot_direct_name_hint, 14), row(2))
        hotspotName = EditText(this).apply {
            id = R.id.hotspot_name
            setSingleLine(true)
            setHint(R.string.hotspot_name_hint)
            setText(savedCredentials.name)
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        }
        body.addView(hotspotName, row(2))
        body.addView(label(R.string.hotspot_password, 16, bold = true), row(6))
        hotspotPassword = EditText(this).apply {
            id = R.id.hotspot_password
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setHint(R.string.hotspot_password_hint)
            setText(savedCredentials.password)
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        }
        body.addView(hotspotPassword, row(2))
        val limits = networkSettings().hotspotLimits()
        rateRow = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        rate = rateRow.addSpinner(R.id.hotspot_rate, R.string.hotspot_rate, RATES.map(::rateName), RATES.indexOf(limits.lteKbps))
        lowerRate = rateRow.addSpinner(R.id.hotspot_rate_lower, R.string.hotspot_rate_lower, RATES.map(::rateName), RATES.indexOf(limits.lowerKbps))
        uploadRate = rateRow.addSpinner(R.id.hotspot_upload_rate, R.string.hotspot_upload_rate, UPLOAD_RATES.map(::rateName), UPLOAD_RATES.indexOf(limits.uploadKbps))
        budget = rateRow.addSpinner(R.id.hotspot_budget, R.string.hotspot_budget, BUDGETS.map {
            if (it == 0) getString(R.string.hotspot_budget_none) else getString(R.string.hotspot_budget_value, it)
        }, BUDGETS.indexOf(limits.budgetMb))
        budgetActionRow = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        budgetAction = budgetActionRow.addSpinner(
            R.id.hotspot_budget_action, R.string.hotspot_budget_action,
            listOf(getString(R.string.hotspot_budget_slow), getString(R.string.hotspot_budget_pause)), limits.budgetAction.ordinal,
        )
        rateRow.addView(budgetActionRow)

        start = Button(this).apply {
            id = R.id.hotspot_start_button
            isAllCaps = false
            setTextColor(0xFF10181A.toInt())
            backgroundTintList = ColorStateList.valueOf(0xFFCBF58D.toInt())
            setOnClickListener {
                if (SharingState.value.enabled) {
                    startService(Intent(this@HotspotActivity, HotspotService::class.java).setAction(HotspotService.ACTION_STOP))
                } else {
                    requestSharing()
                }
            }
        }
        body.addView(start, row(15))
        status = label(R.string.hotspot_idle, 16, bold = true).apply {
            id = R.id.hotspot_status
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        body.addView(status, row(12))
        usageLabel = label(R.string.hotspot_idle, 14).apply { id = R.id.hotspot_usage }
        body.addView(usageLabel, row(8))
        credentials = label(R.string.hotspot_idle, 16).apply {
            id = R.id.hotspot_credentials
            setTextIsSelectable(true)
        }
        body.addView(credentials, row(12))
        joinQr = ImageView(this).apply {
            id = R.id.hotspot_qr
            contentDescription = getString(R.string.hotspot_qr)
        }
        body.addView(joinQr, LinearLayout.LayoutParams(dp(200), dp(200)).apply { topMargin = dp(12) })
        copyProxy = Button(this).apply {
            id = R.id.hotspot_copy_proxy
            isAllCaps = false
            setText(R.string.hotspot_copy_proxy)
            setOnClickListener {
                val access = SharingState.value.access ?: return@setOnClickListener
                getSystemService(ClipboardManager::class.java).setPrimaryClip(
                    ClipData.newPlainText(getString(R.string.hotspot_copy_proxy), "${access.host}:${access.port}")
                )
                if (Build.VERSION.SDK_INT < 33) Toast.makeText(this@HotspotActivity, R.string.hotspot_proxy_copied, Toast.LENGTH_SHORT).show()
            }
        }
        body.addView(copyProxy, row(6))
        instructions = label(R.string.hotspot_use_proxy, 15)
        body.addView(instructions, row(8))
        body.addView(rateRow, row(14))
        modes.setOnCheckedChangeListener { _, _ -> render(SharingState.value) }
        budget.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                render(SharingState.value)
            }
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        setContentView(scroll)
        render(SharingState.value)
    }

    override fun onStart() {
        super.onStart()
        SharingState.add(refresh)
    }

    override fun onStop() {
        SharingState.remove(refresh)
        super.onStop()
    }

    private fun render(current: SharingStatus) {
        hotspotName.isEnabled = !current.enabled
        hotspotPassword.isEnabled = !current.enabled
        rateRow.visibility = if (modes.checkedRadioButtonId == R.id.hotspot_mode_limit) View.VISIBLE else View.GONE
        for (index in 0 until modes.childCount) modes.getChildAt(index).isEnabled = !current.enabled
        listOf(rate, lowerRate, uploadRate, budget, budgetAction).forEach { it.isEnabled = !current.enabled }
        budgetActionRow.visibility = if (budget.selectedItemPosition > 0) View.VISIBLE else View.GONE
        start.setText(if (current.enabled) R.string.hotspot_stop else R.string.hotspot_start)
        val summary = if (current.enabled && current.connection != Connection.UNKNOWN) {
            getString(R.string.hotspot_status_with_network, current.text(this), getString(current.connection.title))
        } else {
            current.text(this)
        }
        status.text = if (current.enabled && current.uploadKbps > 0) {
            "$summary\n${getString(R.string.hotspot_upload_active, mbps(current.uploadKbps))}"
        } else {
            summary
        }
        val today = current.usage?.forDay(LocalDate.now()) ?: HotspotUsage(this).snapshot()
        val usage = getString(R.string.hotspot_usage, Formatter.formatShortFileSize(this, today.total), Formatter.formatShortFileSize(this, today.below5g))
        val selectedBudget = when {
            current.enabled -> current.budgetMb
            modes.checkedRadioButtonId == R.id.hotspot_mode_limit -> BUDGETS[budget.selectedItemPosition.coerceAtLeast(0)]
            else -> 0
        }
        usageLabel.text = if (selectedBudget > 0) "$usage\n${getString(R.string.hotspot_usage_budget, selectedBudget)}" else usage
        val access = current.access
        credentials.visibility = if (access == null) View.GONE else View.VISIBLE
        instructions.visibility = credentials.visibility
        joinQr.visibility = credentials.visibility
        copyProxy.visibility = credentials.visibility
        if (access != shownAccess) {
            shownAccess = access
            joinQr.setImageBitmap(access?.let { WifiJoinQr.create(it, dp(200)) })
        }
        if (access != null) {
            credentials.text = getString(R.string.hotspot_credentials, access.ssid, access.password, access.host, access.port)
        }
    }

    private fun requestSharing() {
        if (readCredentials() == null) return
        if (getSystemService(WifiManager::class.java)?.isWifiEnabled != true) {
            SharingState.update(SharingStatus(label = R.string.hotspot_direct_enable_wifi))
            try {
                startActivity(Intent(Settings.Panel.ACTION_WIFI))
            } catch (_: ActivityNotFoundException) {
                startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
            }
            return
        }
        val required = if (Build.VERSION.SDK_INT >= 33) {
            arrayOf(Manifest.permission.READ_PHONE_STATE, Manifest.permission.NEARBY_WIFI_DEVICES)
        } else {
            arrayOf(Manifest.permission.READ_PHONE_STATE, Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
        }
        val missing = required.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) beginSharing() else requestPermissions(required, SHARING_PERMISSION)
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code == SHARING_PERMISSION) {
            if (results.isNotEmpty() && results.all { it == PackageManager.PERMISSION_GRANTED }) {
                beginSharing()
            } else {
                SharingState.update(SharingStatus(label = R.string.hotspot_permission_needed))
            }
        }
    }

    private fun beginSharing() {
        val credentials = readCredentials() ?: return
        val mode = if (modes.checkedRadioButtonId == R.id.hotspot_mode_off) HotspotMode.TURN_OFF else HotspotMode.LIMIT_SPEED
        networkSettings().edit().putInt("sharing_mode", mode.ordinal)
            .putString(HOTSPOT_NAME, credentials.name)
            .putString(HOTSPOT_PASSWORD, credentials.password)
            .putInt("sharing_rate", RATES[rate.selectedItemPosition])
            .putInt("sharing_lower_rate", RATES[lowerRate.selectedItemPosition])
            .putInt("sharing_upload_rate", UPLOAD_RATES[uploadRate.selectedItemPosition])
            .putInt("sharing_budget_mb", BUDGETS[budget.selectedItemPosition])
            .putInt("sharing_budget_action", budgetAction.selectedItemPosition).apply()
        val request = Intent(this, HotspotService::class.java).setAction(HotspotService.ACTION_START)
        try {
            SharingState.update(SharingStatus(enabled = true, label = R.string.hotspot_starting))
            startForegroundService(request)
        } catch (_: RuntimeException) {
            SharingState.update(SharingStatus(label = R.string.hotspot_unavailable))
        }
    }

    private fun readCredentials(): HotspotCredentials? {
        val credentials = HotspotCredentials(hotspotName.text.toString(), hotspotPassword.text.toString())
        if (!credentials.validName()) {
            hotspotName.error = getString(R.string.hotspot_name_invalid)
            hotspotName.requestFocus()
            return null
        }
        if (!credentials.validPassword()) {
            hotspotPassword.error = getString(R.string.hotspot_password_invalid)
            hotspotPassword.requestFocus()
            return null
        }
        return credentials
    }

    private fun rateName(kbps: Int): String = if (kbps == 0) getString(R.string.hotspot_unlimited)
        else getString(R.string.hotspot_rate_value, mbps(kbps))

    private fun LinearLayout.addSpinner(viewId: Int, labelId: Int, values: List<String>, selected: Int): Spinner {
        addView(label(labelId, 15), row(9))
        val spinner = Spinner(this@HotspotActivity).apply {
            id = viewId
            contentDescription = getString(labelId)
            adapter = ArrayAdapter(this@HotspotActivity, android.R.layout.simple_spinner_item, values).apply {
                setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            setSelection(selected.coerceAtLeast(0))
        }
        addView(spinner)
        return spinner
    }

    private fun option(viewId: Int, textId: Int) = RadioButton(this).apply {
        id = viewId
        setText(textId)
        textSize = 16f
        minimumHeight = dp(48)
    }

    private fun label(textId: Int, size: Int, bold: Boolean = false) = TextView(this).apply {
        setText(textId)
        textSize = size.toFloat()
        setTextColor(0xFFF1F8F0.toInt())
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private fun row(top: Int) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    companion object {
        private const val SHARING_PERMISSION = 20
        private val RATES = listOf(250, 500, 1000, 2000, 5000, 10000)
        private val UPLOAD_RATES = listOf(0, 250, 500, 1000, 2000, 5000)
        private val BUDGETS = listOf(0, 100, 500, 1000, 2000)
    }
}
